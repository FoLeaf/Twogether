FROM alpine:3.22
RUN apk add --no-cache ca-certificates tzdata

WORKDIR /pb
COPY --chmod=0755 pocketbase /usr/local/bin/pocketbase
COPY pb_hooks/ /pb/pb_hooks/
COPY pb_migrations/ /pb/pb_migrations/

ENTRYPOINT ["/usr/local/bin/pocketbase"]
CMD ["serve", "--http=0.0.0.0:8090", "--dir=/pb/pb_data", "--hooksDir=/pb/pb_hooks", "--migrationsDir=/pb/pb_migrations", "--automigrate=false", "--hooksWatch=false", "--hooksPool=2", "--dev=false"]
