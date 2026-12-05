FROM ghcr.io/xu-cheng/texlive-historic-debian:2025@sha256:d3e42adc0c8d84bc913bfc33571feaf7037616260a771bb6f027504661568bf6

ARG PLANTUML_VERSION=1.2025.10
ARG PLANTUML_SHA256=4a01ea09b317180fb8e7eef712dfdca725409d2ee1919e4b5adfe9d8362b6fe5

RUN apt-get update \
    && apt-get install -y --no-install-recommends \
       ca-certificates curl fontconfig fonts-noto-cjk graphviz \
       librsvg2-bin openjdk-21-jre-headless poppler-utils util-linux \
    && rm -rf /var/lib/apt/lists/* \
    && curl --fail --show-error --silent --location --retry 3 \
       "https://github.com/plantuml/plantuml/releases/download/v${PLANTUML_VERSION}/plantuml.jar" \
       --output /opt/plantuml.jar \
    && echo "${PLANTUML_SHA256}  /opt/plantuml.jar" | sha256sum --check \
    && fc-cache -f

# The disposable container runs with the host user's UID.
RUN chmod 1777 /var/cache/fontconfig

WORKDIR /report
