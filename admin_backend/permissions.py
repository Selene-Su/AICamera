"""Staff authorization shared by the console, protected reads and business operations."""
from django.core.exceptions import PermissionDenied


def has_staff_permission(actor, permission=None):
    return actor.is_active and actor.is_staff and (
        permission is None or actor.has_perm("admin_backend." + permission))


def require_staff(actor, permission=None):
    if not has_staff_permission(actor, permission):
        raise PermissionDenied
