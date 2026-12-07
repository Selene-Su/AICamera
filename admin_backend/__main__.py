"""Run one shared team AI service and the gallery console."""
import argparse
import logging
import os

from django.core.management import call_command
from django.core.files import locks
from waitress import create_server

from server.protocol import MAX_BODY


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8787)
    options = parser.parse_args()
    logging.basicConfig(level=logging.INFO)
    from .wsgi import application
    from .models import CloudRequest
    from django.conf import settings
    from django.db import connection
    from django.db.migrations.executor import MigrationExecutor
    from whitenoise import WhiteNoise

    slots = int(os.environ.get("AICAMERA_HTTP_CONCURRENCY", "8"))
    if not 1 <= slots <= 64:
        parser.error("AICAMERA_HTTP_CONCURRENCY must be between 1 and 64")
    with (settings.DATA_DIR / "server.lock").open("a+b") as lock_file:
        if not locks.lock(lock_file, locks.LOCK_EX | locks.LOCK_NB):
            parser.exit(1, "A team server is already using this data directory.\n")
        executor = MigrationExecutor(connection)
        if executor.migration_plan(executor.loader.graph.leaf_nodes()):
            parser.exit(1, "Database migrations pending. Run python manage.py migrate in this environment, then restart.\n")
        call_command("collectstatic", interactive=False, verbosity=0)
        app = WhiteNoise(application, root=settings.STATIC_ROOT, prefix=settings.STATIC_URL)
        server = create_server(app, host=options.host, port=options.port, threads=slots + 4,
                               max_request_body_size=MAX_BODY + 1, channel_timeout=90,
                               url_scheme="https" if settings.SESSION_COOKIE_SECURE else "http")
        try:
            recovered = CloudRequest.objects.filter(outcome="pending").update(
                outcome="unknown", reason_code="PROCESS_RESTART")
            if recovered:
                logging.warning("Recovered %d unfinished AI request records", recovered)
            server.print_listen("Serving on http://{}:{}")
            server.run()
        finally:
            server.close()


if __name__ == "__main__":
    main()
