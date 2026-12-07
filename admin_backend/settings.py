import os
import secrets
import tempfile
from pathlib import Path

from server.protocol import MAX_BODY

BASE_DIR = Path(__file__).resolve().parent.parent
DATA_DIR = Path(os.environ.get("AICAMERA_DATA_DIR", BASE_DIR / ".gallery-data"))
DATA_DIR.mkdir(mode=0o700, parents=True, exist_ok=True)


def local_secret():
    path = DATA_DIR / "django.key"
    if not path.exists():
        with tempfile.NamedTemporaryFile(dir=DATA_DIR, delete=False) as candidate:
            candidate.write(secrets.token_urlsafe(64).encode("ascii"))
        try:
            os.link(candidate.name, path)
        except FileExistsError:
            pass
        finally:
            os.unlink(candidate.name)
    return path.read_text()


SECRET_KEY = os.environ.get("DJANGO_SECRET_KEY") or local_secret()
DEBUG = False
ALLOWED_HOSTS = os.environ.get("AICAMERA_ALLOWED_HOSTS", "localhost,127.0.0.1,[::1]").split(",")
ROOT_URLCONF = "admin_backend.urls"
WSGI_APPLICATION = "admin_backend.wsgi.application"
INSTALLED_APPS = [
    "django.contrib.auth", "django.contrib.contenttypes", "django.contrib.sessions",
    "django.contrib.messages", "django.contrib.staticfiles", "admin_backend",
]
MIDDLEWARE = [
    "django.middleware.security.SecurityMiddleware",
    "django.contrib.sessions.middleware.SessionMiddleware", "django.middleware.common.CommonMiddleware",
    "django.middleware.csrf.CsrfViewMiddleware", "django.contrib.auth.middleware.AuthenticationMiddleware",
    "django.contrib.messages.middleware.MessageMiddleware", "django.middleware.clickjacking.XFrameOptionsMiddleware",
]
DATABASES = {"default": {
    "ENGINE": "django.db.backends.sqlite3", "NAME": DATA_DIR / "team.sqlite3",
    "OPTIONS": {"transaction_mode": "IMMEDIATE", "timeout": 15},
    "TEST": {"NAME": Path(tempfile.gettempdir()) / f"aicamera-gallery-test-{os.getpid()}.sqlite3"},
}}
AUTH_USER_MODEL = "admin_backend.Account"
AUTH_PASSWORD_VALIDATORS = [
    {"NAME": "django.contrib.auth.password_validation." + name}
    for name in ("UserAttributeSimilarityValidator", "MinimumLengthValidator", "CommonPasswordValidator",
                 "NumericPasswordValidator")
]
TEMPLATES = [{"BACKEND": "django.template.backends.django.DjangoTemplates", "APP_DIRS": True,
              "OPTIONS": {"context_processors": [
                  "django.template.context_processors.request", "django.contrib.auth.context_processors.auth",
                  "django.contrib.messages.context_processors.messages",
              ]}}]
DEFAULT_AUTO_FIELD = "django.db.models.BigAutoField"
LANGUAGE_CODE = "zh-hans"
TIME_ZONE = "Asia/Shanghai"
USE_TZ = True
LOGIN_URL = "/admin/login/"
STATIC_URL = "/static/"
STATIC_ROOT = DATA_DIR / "static"
SECURE_CONTENT_TYPE_NOSNIFF = True
SESSION_COOKIE_HTTPONLY = True
SESSION_COOKIE_SECURE = CSRF_COOKIE_SECURE = os.environ.get("AICAMERA_HTTPS") == "1"
DATA_UPLOAD_MAX_MEMORY_SIZE = MAX_BODY
DATA_UPLOAD_MAX_NUMBER_FILES = 4
DATA_UPLOAD_MAX_NUMBER_FIELDS = 64
