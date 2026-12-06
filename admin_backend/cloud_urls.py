from django.urls import path

from .cloud import cloud_request


urlpatterns = [
    path("v1/composition", cloud_request),
    path("v1/composition/select", cloud_request),
    path("v1/filters", cloud_request),
]
