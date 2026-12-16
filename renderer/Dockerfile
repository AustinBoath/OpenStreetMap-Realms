FROM debian:bookworm-slim
ENV LANG=C.UTF-8
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends python3-mapnik postgresql-15-postgis-3 postgresql-15 osm2pgsql fonts-noto-core fonts-noto-extra fonts-dejavu-core && rm -rf /var/lib/apt/lists/* && mkdir -p /run/postgresql && chown postgres /run/postgresql
USER postgres
WORKDIR /style
ENV PATH=/usr/lib/postgresql/15/bin:$PATH
ENTRYPOINT ["/usr/bin/python3","-u","/style/renderer/worker.py"]
