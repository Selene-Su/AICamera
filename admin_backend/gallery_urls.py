from django.urls import path

from . import gallery


urlpatterns = [
    path("themes", gallery.themes),
    path("works", gallery.works),
    path("works/<int:work_id>", gallery.work_detail),
    path("works/<int:work_id>/image", gallery.work_image, name="gallery_image"),
    path("works/<int:work_id>/withdraw", gallery.withdraw),
    path("me/works", gallery.my_works),
]
