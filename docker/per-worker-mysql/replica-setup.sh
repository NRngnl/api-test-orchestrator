#!/bin/sh
set -eu

position=$(mysql -h mysql -uroot -N -e 'SHOW BINARY LOG STATUS' 2>/dev/null || mysql -h mysql -uroot -N -e 'SHOW MASTER STATUS')
log_file=$(echo "$position" | cut -f1)
log_position=$(echo "$position" | cut -f2)

mysql -h mysql-replica -uroot -e "
  STOP REPLICA;
  CHANGE REPLICATION SOURCE TO SOURCE_HOST='mysql', SOURCE_USER='root', SOURCE_PASSWORD='${MYSQL_PWD:-}',
    SOURCE_LOG_FILE='$log_file', SOURCE_LOG_POS=$log_position, GET_SOURCE_PUBLIC_KEY=1;
  START REPLICA;"

attempt=0
until mysql -h mysql-replica -uroot -e 'SHOW REPLICA STATUS\G' | grep -q 'Replica_SQL_Running: Yes' \
    && mysql -h mysql-replica -uroot -e 'SHOW REPLICA STATUS\G' | grep -q 'Replica_IO_Running: Yes'; do
  attempt=$((attempt + 1))
  if [ "$attempt" -ge 60 ]; then
    echo "replication did not start" >&2
    mysql -h mysql-replica -uroot -e 'SHOW REPLICA STATUS\G' >&2
    exit 1
  fi
  sleep 1
done

mysql -h mysql-replica -uroot -e 'SET GLOBAL read_only = ON, super_read_only = ON'
