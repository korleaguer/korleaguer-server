#!/bin/bash
# MySQL 이미지가 빈 볼륨에서 처음 DB를 만들 때 한 번만 돈다(/docker-entrypoint-initdb.d, compose.yaml).
# API가 평소 쓰는 계정 korleaguer_app을 만든다: 데이터 읽기·추가·수정·삭제만 하고 표 구조는 바꾸지 못한다.
# 표 구조를 바꾸는 Flyway는 MYSQL_USER(korleaguer) 계정으로 돈다. 이미 DB가 있는 서버는 README 'DB 계정'의 명령으로 만든다.
set -euo pipefail
: "${MYSQL_APP_PASSWORD:?mysql.env에 MYSQL_APP_PASSWORD가 없습니다(server-setup.sh가 만듦)}"
MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -uroot <<SQL
CREATE USER 'korleaguer_app'@'%' IDENTIFIED BY '${MYSQL_APP_PASSWORD}';
GRANT SELECT, INSERT, UPDATE, DELETE ON \`${MYSQL_DATABASE}\`.* TO 'korleaguer_app'@'%';
SQL
