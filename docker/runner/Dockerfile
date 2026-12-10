FROM public.ecr.aws/amazoncorretto/amazoncorretto:27.0.1-al2023-headless@sha256:a4dfd6e0c157729142e7de3979470f48fe2337f36e1d25881e320524f1fb5faa

ARG ORCHESTRATOR_VERSION
ARG MYSQL_CONNECTOR_VERSION=26.10.0
ARG MYSQL_CONNECTOR_SHA256=cef70caf532833c9ab8f41f74773ce22c08bf503fad215c9c2ee1e9db87e759e

WORKDIR /app

RUN dnf install -yq ca-certificates gzip mailcap openssl tar \
  && dnf clean all

RUN mkdir -p /app/lib /go/bin /etc/pki/ca-trust/source/anchors

COPY target/api-test-orchestrator-${ORCHESTRATOR_VERSION}.jar /app/api-test-orchestrator.jar

RUN curl -fsSL \
  "https://repo1.maven.org/maven2/com/mysql/mysql-connector-j/${MYSQL_CONNECTOR_VERSION}/mysql-connector-j-${MYSQL_CONNECTOR_VERSION}.jar" \
  -o "/app/lib/mysql-connector-j-${MYSQL_CONNECTOR_VERSION}.jar" \
  && echo "${MYSQL_CONNECTOR_SHA256}  /app/lib/mysql-connector-j-${MYSQL_CONNECTOR_VERSION}.jar" | sha256sum -c -

COPY --chmod=755 docker/runner/entrypoint.sh /usr/local/bin/api-test-orchestrator-entrypoint

ENV PATH="/usr/local/bin:${PATH}" \
    ATO_CLASSPATH="/app/api-test-orchestrator.jar:/app/lib/*:/mocks:/shareutils:/app" \
    ATO_MOCK_SSL_GENERATE=false \
    ATO_MOCK_SSL_SUBJECT="/CN=localhost" \
    ATO_MOCK_SSL_SAN="DNS:localhost" \
    ATO_TRUST_MOCK_SSL_CERT=true

ENTRYPOINT ["api-test-orchestrator-entrypoint"]
CMD ["--config", "/app/api-test-orchestrator.yml"]
