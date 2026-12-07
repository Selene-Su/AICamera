from django.db import migrations, models


class Migration(migrations.Migration):
    dependencies = [("admin_backend", "0001_initial")]
    operations = [
        migrations.AddField(
            model_name="work",
            name="guest_visible",
            field=models.BooleanField(default=False),
        ),
    ]
