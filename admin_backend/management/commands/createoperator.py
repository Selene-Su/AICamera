"""Provision a staff account with explicitly selected console permissions."""
from getpass import getpass

from django.contrib.auth.models import Group, Permission
from django.contrib.auth.password_validation import validate_password
from django.core.exceptions import ValidationError
from django.core.management.base import BaseCommand, CommandError
from django.db import transaction

from admin_backend.models import Account


ROLES = {
    "accounts": ("view_account", "add_account", "reset_camera_password", "set_cloud", "view_cloudrequest"),
    "themes": ("manage_themes",),
    "review": ("review_works",),
    "audit": ("view_adminaction",),
}


class Command(BaseCommand):
    help = "创建职员账号并授予选定的后台角色"

    def add_arguments(self, parser):
        parser.add_argument("username")
        parser.add_argument("roles", nargs="+", choices=ROLES)

    def handle(self, username, roles, **options):
        staff = Account(username=Account.normalize_username(username), is_staff=True)
        try:
            staff.full_clean(exclude=["password"])
            password = getpass("职员初始密码: ")
            if password != getpass("再次输入密码: "):
                raise CommandError("两次输入的密码不同")
            validate_password(password, staff)
        except ValidationError as exc:
            raise CommandError(" ".join(exc.messages)) from exc
        staff.set_password(password)
        with transaction.atomic():
            staff.save(force_insert=True)
            for role in set(roles):
                group, _ = Group.objects.get_or_create(name="gallery-" + role)
                for code in ROLES[role]:
                    group.permissions.add(Permission.objects.get(content_type__app_label="admin_backend",
                                                                codename=code))
                staff.groups.add(group)
        self.stdout.write(self.style.SUCCESS("已创建职员 " + staff.username))
