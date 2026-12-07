from django.db import migrations


def grant_to_account_operators(apps, schema_editor):
    group = apps.get_model("auth", "Group").objects.filter(name="gallery-accounts").first()
    if group is not None:
        content_type, _ = apps.get_model("contenttypes", "ContentType").objects.get_or_create(
            app_label="admin_backend", model="account")
        permission, _ = apps.get_model("auth", "Permission").objects.get_or_create(
            content_type=content_type, codename="reset_camera_password", defaults={"name": "重置相机账号密码"})
        group.permissions.add(permission)


def revoke_from_account_operators(apps, schema_editor):
    group = apps.get_model("auth", "Group").objects.filter(name="gallery-accounts").first()
    if group is not None:
        group.permissions.remove(*group.permissions.filter(
            content_type__app_label="admin_backend", content_type__model="account", codename="reset_camera_password"))


class Migration(migrations.Migration):
    dependencies = [("admin_backend", "0002_work_guest_visible")]
    operations = [
        migrations.AlterModelOptions(
            name="account", options={"permissions": [
                ("set_cloud", "停启相机账号的团队云"), ("reset_camera_password", "重置相机账号密码")]}),
        migrations.RunPython(grant_to_account_operators, revoke_from_account_operators),
    ]
