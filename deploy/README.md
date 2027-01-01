# 코리거 배포(서버: pigeon.ddns.net)

develop에 PR이 병합되면 GitHub Actions가 테스트하고 Docker 이미지를 만들어 GHCR(GitHub 이미지 저장소)에 올리고,
SSH로 서버에 접속해 새 이미지로 바꾼다(지속 배포, 사람이 '배포'를 누르지 않는다). 서버는 이 폴더의 `compose.yaml`로 컨테이너를 띄운다(웹·API·DB·Caddy, 로그를 모으는 VictoriaLogs·수집기).

```
인터넷 ─80/443→ caddy(HTTPS 인증서 자동) → web(Next.js) → api(Spring Boot) → mysql(MySQL 8.4)
                    └─ 로그인 주소 둘만 → api             api·mysql은 밖으로 포트를 열지 않는다
컨테이너 로그·접근 기록 → otel-collector(수집기) → victorialogs(로그 저장·검색, 서버 127.0.0.1에만 연다)
```

- **배포 시작:** 저장소마다 develop 병합(푸시). 문서·테스트만 바뀐 푸시는 건너뛴다. API는 `korleaguer-server`, 웹은 `korleaguer-web`에서 따로 나간다.
- **순서:** 테스트(CI) → 이미지(SBOM·출처 증명 포함) → 서버 교체 → (웹) 공개 주소 `/healthz`가 그 커밋을 주는지 확인 → main을 배포한 커밋에 맞춤.
- **배포 구분:** 버전 번호 없이 커밋 해시로 구분한다. 이미지 이름표는 `sha-1a2b3c4`(병합된 커밋의 앞 7자리)이고, 배포 기록은 저장소 Actions의 `deploy` 실행 목록이다.
- **끊김 없이 바꾸기(블루-그린):** 웹·API는 자리가 둘(blue·green)이다. 쉬는 자리에 새 버전을 띄워 healthy가 되고 데워지면(아래) Caddy가 그쪽으로 보내고, 옛 자리를 멈춘다. 웹은 옛 자리로 이미 간 요청이 끝난 뒤(옛 자리 포트의 연결이 0개, 최대 15초) 멈추고, API는 멈출 때 하던 요청을 마치고 내려가므로(graceful) 바로 멈춘다. 새 것이 정상이 안 되면 지우고 옛 자리가 그대로 받는다.
- **데우기:** 막 뜬 자바·Node는 처음 몇 번이 느리다. API는 미리 채우기(홈·선수·내 선수 카드)를 마칠 때까지(`/actuator/warm`, 최대 3분), 웹은 주요 화면(홈·선수·내 선수·선수 상세 전부)을 한 회에 동시에, 두 회 불러 본 뒤에 넘긴다. 그래서 배포 직후 첫 방문도 데워진 서버가 받는다.
- **컨테이너 이름:** `korleaguer-caddy`, `korleaguer-mysql`, `korleaguer-web-blue`/`-green`, `korleaguer-api-blue`/`-green`. 지금 받는 쪽은 `.env`의 `WEB_LIVE`·`API_LIVE`(아래 "블루-그린"). 웹 → API도 Caddy(`caddy:8080`, 안쪽에서만)를 거친다.
- **API 배포 전 DB 백업:** `backups/`에 `before-<이미지 이름표>` 덤프(예 `before-sha-1a2b3c4`). 매일 04:30에도 백업한다. 종류별로 따로 남긴다: 매일 백업 14개(2주), 배포 전·수동 백업 5개(배포가 잦아도 매일 백업이 밀려나지 않게).
- **되돌리기(롤백):** Actions → deploy → Run workflow에 되돌릴 커밋(예 `1a2b3c4`)을 넣는다. 서버에 최근 3개 이미지가 남아 있고, 그보다 오래된 것은 GHCR에서 받는다. 되돌리기는 main을 옮기지 않는다(아래 "되돌리기·직접 배포").
- **보안:** 배포 전용 계정 `deploy`의 SSH 키는 저장소마다 따로이고, 키마다 "그 서비스 배포" 명령 하나만 실행된다(셸·포트 포워딩 불가). 서버 호스트 키를 고정해 다른 서버에는 접속하지 않는다. 서버가 GHCR에서 이미지를 받을 때는 그 배포 job의 임시 토큰만 쓰고 지운다.

## 처음 한 번: 준비

비밀값(SSH 개인키, 토큰, 비밀번호)은 대화창이나 이슈에 붙여넣지 말고 아래 명령으로 직접 넣는다.

### 1. 내 컴퓨터에서 배포용 SSH 키 2개 만들기

```bash
ssh-keygen -t ed25519 -N "" -C gha-korleaguer-server -f ~/.ssh/korleaguer-deploy-server
ssh-keygen -t ed25519 -N "" -C gha-korleaguer-web -f ~/.ssh/korleaguer-deploy-web
```

### 2. 이 폴더와 공개키를 서버로 복사하고 준비 스크립트 실행

```bash
scp -r deploy ~/.ssh/korleaguer-deploy-server.pub ~/.ssh/korleaguer-deploy-web.pub 내계정@pigeon.ddns.net:~/korleaguer-setup/
ssh 내계정@pigeon.ddns.net
cd ~/korleaguer-setup/deploy
sudo ./server-setup.sh \
  --server-key "$(cat ../korleaguer-deploy-server.pub)" \
  --web-key "$(cat ../korleaguer-deploy-web.pub)"
```

- Debian·Ubuntu 계열에서 동작한다(Docker가 없으면 Docker 공식 저장소에서 설치).
- Docker 설정(`/etc/docker/daemon.json`)도 넣는다: 로그 기본 상한, live-restore(Docker가 업데이트 등으로 다시 켜져도 컨테이너를 끄지 않음).
- 보안 자동 업데이트를 켠다(`/etc/apt/apt.conf.d/99korleaguer-auto-upgrades`): Ubuntu 보안 저장소 패키지만 매일 새벽 6시 무렵 깐다. Docker 저장소는 빼고, 자동 재부팅은 하지 않는다(아래 "서버 OS 업데이트").
  파일이 없을 때만 쓰고 `systemctl reload docker`로 적용한다(컨테이너는 그대로). 다른 설정이 이미 있으면 덮어쓰지 않고 넣을 값을 알려 준다.
- 마지막에 GitHub에 넣을 값(`DEPLOY_HOST`, `DEPLOY_PLATFORM`, `DEPLOY_KNOWN_HOSTS`)과 서버 키 지문을 출력한다.
- 비밀번호 로그인·root 로그인을 끄려면 `--harden-ssh`를 붙인다. **지금 쓰는 계정이 SSH 키로 로그인되는지 먼저 확인할 것**(아니면 서버에 못 들어가게 된다).
- 다시 실행해도 된다. 이미 있는 비밀 파일(`api.env`, `mysql.env`, `.env`)은 그대로 두고, 같은 서비스의 배포 키는 새 키로 바뀐다.

### 3. 공유기 포트

- HTTPS: 밖에서 80·443이 서버로 들어와야 Caddy가 인증서를 받는다(공유기 포트포워딩 80·443 → 서버).
  아직 안 되면 서버의 `/srv/korleaguer/.env`에서 `SITE_ADDRESS=:80`으로 두면 http로만 뜬다.
- SSH: GitHub Actions가 22번으로 들어온다(공유기 22 → 서버). 다른 포트면 `DEPLOY_PORT`를 넣는다.

### 3-1. 서버에 이미 nginx가 80·443을 쓰고 있을 때

Caddy는 서버 안쪽 주소에만 열고, 기존 nginx(인증서 포함)가 그쪽으로 넘기게 한다. `/srv/korleaguer/.env`:

```
SITE_ADDRESS=:80
HTTP_PORT=127.0.0.1:8088
HTTPS_PORT=127.0.0.1:8443
```

nginx 사이트 설정의 `location /`(예: `/etc/nginx/conf.d/korleaguer.conf`):

```nginx
location / {
    proxy_pass http://127.0.0.1:8088;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
}
```

바꾼 뒤 `sudo nginx -t && sudo systemctl reload nginx`. HTTPS 인증서는 nginx(certbot)가 그대로 맡는다.
Caddyfile은 사설 대역(서버 안쪽)에서 온 nginx의 `X-Forwarded-For`·`X-Forwarded-Proto`를 믿도록 되어 있어 실제 접속자 IP와 https 여부가 web·api까지 전달된다.

로그 상한(`logging`)은 컨테이너를 새로 만들 때 적용된다. web·api는 배포 때마다 새로 만들어지고, caddy·mysql은 `docker compose up -d`로 바뀐 설정이 적용된다.

### 4. GitHub에 값 넣기(두 저장소 각각)

```bash
# 개인키는 저장소마다 자기 것만
gh secret set DEPLOY_SSH_KEY -R korleaguer/korleaguer-server < ~/.ssh/korleaguer-deploy-server
gh secret set DEPLOY_SSH_KEY -R korleaguer/korleaguer-web < ~/.ssh/korleaguer-deploy-web

# 서버 준비 스크립트가 출력한 값(두 저장소에 같게)
for repo in korleaguer/korleaguer-server korleaguer/korleaguer-web; do
  gh variable set DEPLOY_HOST -R $repo --body "pigeon.ddns.net"
  gh variable set DEPLOY_PLATFORM -R $repo --body "linux/amd64"   # 출력된 값(arm이면 linux/arm64)
  gh variable set DEPLOY_KNOWN_HOSTS -R $repo --body "pigeon.ddns.net ssh-ed25519 AAAA..."  # 출력된 한 줄 그대로
done
```

Free 조직의 private 저장소는 Environment·조직 secret을 쓸 수 없어서 저장소마다 넣는다.

## 배포하기

PR을 develop에 병합하면 끝이다. 워크플로가 그 커밋을 테스트해 이미지로 만들고 배포한다. 성공하면 main을 그 커밋에 맞춘다.
API와 웹이 함께 바뀌는 변경은 API PR을 먼저 병합한다(웹은 옛 API에도 깨지지 않게 만든다).
실패하면 Actions가 실패로 표시된다(메일 알림).

- 새 컨테이너가 정상(healthy)이 안 돼서 실패했으면 서버는 옛 것 그대로다.
- SSH가 끊겨서 실패했으면 서버는 교체를 끝까지 하므로 이미 새 커밋일 수 있다. `deploy.log`(아래)로 확인한다. 웹은 공개 주소 `/healthz`가 주는 커밋으로도 본다.
- 고친 뒤 다시 병합하거나 그 실행을 '다시 실행'한다. 다시 실행은 그 커밋이 아직 develop 끝일 때만 배포한다. 그 뒤 커밋들이 배포하지 않는 파일(문서, `deploy/`, 모듈의 `src/test/`)만 바꿨으면 괜찮다. 더 새 코드가 develop에 있으면 멈춘다(옛 코드로 덮지 않게). 옛 커밋을 다시 내려면 아래 되돌리기를 쓴다.
- 'main을 배포한 커밋에 맞추기'만 빨간불이면 배포는 끝난 것이다. 그냥 두면 다음 병합 배포가 main을 함께 맞춘다. 급하면 `gh api -X POST repos/<저장소>/merges -f base=main -f head=<커밋>`.
- 배포 단계가 시작된 뒤 실행을 취소해도 서버는 교체를 끝까지 한다(실행은 '취소됨'으로 남고 main은 맞추지 않는다).

병합이 이어지면 테스트·이미지 만들기는 앞 배포를 기다리지 않고 바로 돌고, '서버에 배포'만 하나씩 차례로 돈다(기다리는 배포는 취소되지 않는다, 최대 100개). 차례가 왔을 때 develop에 더 새 배포 대상 커밋이 있으면 그 실행은 배포하지 않고 성공으로 끝난다(더 새 커밋의 배포가 그 변경까지 내보낸다. main도 옮기지 않는다). 그래서 차례가 뒤바뀌어도 옛 코드가 새 코드를 덮지 않는다.

- 진행 상황: 저장소 Actions 탭의 `deploy`. 서버에도 `/srv/korleaguer/deploy.log`에 남는다(SSH가 중간에 끊겨도 배포는 끝까지 간다)
- 서버에서 보기: 아래처럼 deploy 계정으로 들어가서 본다(`/srv/korleaguer`는 deploy 계정만 열 수 있다)

```bash
sudo -iu deploy
cd /srv/korleaguer
docker ps --format '{{.Names}}\t{{.Image}}\t{{.Status}}'   # 멈춘 옛 자리까지 보려면 docker ps -a
grep -E '_LIVE=|_TAG=' .env                               # 지금 받는 자리와 태그
docker logs -f korleaguer-api-$(grep '^API_LIVE=' .env | cut -d= -f2) | jq -R -r 'fromjson? | .["@timestamp"] + " " + .log.level + " " + .message'   # API 로그는 JSON(아래 '로그 모아 보기'). JSON이 아닌 줄은 건너뛴다
ls -lt container-logs | head                             # 지난 컨테이너의 로그(아래)
```

- **지난 로그:** 컨테이너를 새로 만들면 그 Docker 로그도 지워진다. 그래서 배포 스크립트가 쉬던 자리를 새로 만들거나 실패한 새 자리를 지우기 직전에 그 로그를 `/srv/korleaguer/container-logs/<컨테이너>-<옮긴 날>.log`로 옮겨 둔다(2026-12부터, 줄마다 시각이 붙는다). 30일이 지난 파일은 배포 때 지운다(`KORLEAGUER_LOG_KEEP_DAYS`). 예: `grep -h '"level":"ERROR"' container-logs/korleaguer-api-*.log | tail`(2026-12-02부터 API 로그는 JSON이다). 여러 날을 찾을 때는 아래 '로그 모아 보기'가 편하다

## 블루-그린(자리 둘)

- 서비스마다 `blue`·`green` 두 자리(`korleaguer-web-blue` 등)가 있고, 지금 받는 쪽은 `.env`의 `WEB_LIVE`·`API_LIVE`다. 자리마다 이미지 태그는 `WEB_BLUE_TAG`·`WEB_GREEN_TAG`·`API_BLUE_TAG`·`API_GREEN_TAG`, 지금 받는 쪽 태그는 `WEB_TAG`·`API_TAG`다.
- Caddy가 보내는 곳은 `live/web.caddy`·`live/api.caddy`다. 배포 스크립트가 쓰고 `caddy reload` 한다(하던 요청은 끊기지 않는다). 손으로 고치지 않는다.
- 배포가 끝나면 옛 자리는 지우지 않고 멈춘 채 둔다(`docker ps -a`에 Exited로 보인다). 다음 배포가 그 자리에 새 버전을 띄운다.
- 급하게 바로 전 버전으로 돌아가야 하면(이미지 받기·데우기 없이): 옛 자리를 켜고 healthy가 되면 live 파일을 그쪽으로 바꾼다. 보통은 아래 "되돌리기"를 쓴다(데운 뒤 넘긴다).

```bash
sudo -iu deploy && cd /srv/korleaguer
docker start korleaguer-api-blue        # 옛 자리
# healthy가 되면(docker ps) live/api.caddy의 컨테이너 이름을 korleaguer-api-blue로 고치고
docker exec korleaguer-caddy caddy reload --config /etc/caddy/Caddyfile
sed -i 's/^API_LIVE=.*/API_LIVE=blue/' .env && docker stop korleaguer-api-green
```

## 되돌리기·직접 배포

- GitHub: Actions → deploy → Run workflow → `commit`에 되돌릴 커밋(예 `1a2b3c4`, 그 저장소의 develop 커밋)
  - 배포는 한 번에 하나씩이라, 앞 배포가 도는 동안 되돌리기는 차례를 기다린다(취소되지 않는다). 그 사이 들어온 병합은 되돌리기 뒤에 배포되니, 되돌린 상태를 지키려면 그동안 병합하지 않는다.
  - 되돌리기 실행은 '다시 실행'하지 않는다(그 사이 나간 새 배포를 덮지 않게 워크플로가 막는다). 다시 하려면 Run workflow로 새로 건다.
  - 되돌리기는 main을 옮기지 않는다(강제 푸시를 하지 않는다). main은 '병합으로 마지막에 배포한 코드'로 남고, 지금 서버에 나가 있는 커밋은 deploy 실행 목록(웹은 `/healthz`도)이 정답이다. 다음 병합 배포 때 main이 다시 맞춰진다.
- 서버에서 직접(이미지가 서버에 있을 때): `sudo -iu deploy` 뒤 `KORLEAGUER_SKIP_PULL=1 korleaguer-deploy api sha-1a2b3c4`
- DB 구조가 바뀐 배포를 되돌릴 때는 `backups/`의 `before-sha-…` 덤프로 함께 복원한다.

## 서버 스크립트를 바꿨을 때

`korleaguer-deploy`·`korleaguer-backup`·`korleaguer-alert`를 고쳤으면 서버에 다시 설치한다. 배포 워크플로는 이 파일을 바꾸지 못한다
(배포 키는 배포 명령 하나만 실행할 수 있게 묶여 있다). 내 컴퓨터의 이 저장소 폴더에서:

```bash
scp deploy/korleaguer-deploy deploy/korleaguer-backup deploy/korleaguer-alert 내계정@pigeon.ddns.net: && ssh -t 내계정@pigeon.ddns.net \
  'sudo install -m 755 korleaguer-deploy korleaguer-backup korleaguer-alert /usr/local/bin/ && rm korleaguer-deploy korleaguer-backup korleaguer-alert && echo 설치 완료'
```

(누구나 쓸 수 있는 `/tmp` 대신 내 홈 폴더를 거친다.) 관리용 계정(아래)이 있으면 Claude Code가 `ssh korleaguer-admin`으로 같은 일을 한다.

`compose.yaml`·`Caddyfile`·`otelcol.yaml`·`mysql-init-app-user.sh`를 고쳤으면 `server-setup.sh`를 다시 실행한다(위 "처음 한 번"의 2번). Caddyfile만 바꿨으면 `docker exec korleaguer-caddy caddy reload --config /etc/caddy/Caddyfile`로 바로 읽힌다.

**예전 방식(서비스 `web`·`api`, 숫자 붙는 컨테이너)에서 블루-그린으로 옮기기(2026-11, 한 번만):** 이 폴더를 서버에 복사하고 `sudo bash korleaguer-migrate-blue-green`. 배포 잠금을 잡고 새 파일을 설치한 뒤 caddy·mysql을 새 이름으로 다시 만들고(caddy 몇 초·mysql 수십 초 끊김), 지금 버전 그대로 웹 → API를 새 방식으로 다시 배포한다. 다시 실행해도 된다.

## 관리용 계정(Claude Code)

서버 설정 바꾸기·장애 확인을 Claude Code가 사람에게 비밀번호를 묻지 않고 직접 하도록 관리용 계정 `claude`를 둔다(2026-11-10 결정).
SSH 키로만 로그인되고 비밀번호 없는 sudo라, **서버의 root 권한을 갖는다.** 배포 계정(`deploy`)과는 따로다.

- 내 컴퓨터: 키 `~/.ssh/korleaguer-admin`, 접속 이름 `korleaguer-admin`(`~/.ssh/config`). 작업 폴더의 `.claude/settings.local.json`이
  `ssh korleaguer-admin …` 명령만 묻지 않고 실행되게 허용한다.
- 만들기·키 바꾸기(`add-admin.sh`, 다시 실행해도 된다). 내 컴퓨터의 이 저장소 폴더에서:

```bash
scp deploy/add-admin.sh ~/.ssh/korleaguer-admin.pub 내계정@pigeon.ddns.net: && ssh -t 내계정@pigeon.ddns.net \
  'sudo bash add-admin.sh --user claude --key-file korleaguer-admin.pub && rm -f add-admin.sh korleaguer-admin.pub'
```

- 이 스크립트는 자기가 만든 계정만 다룬다(계정 설명 `korleaguer-admin` 또는 전용 sudo 파일이 있는 계정). 사람·시스템 계정(UID 1000 미만),
  스크립트를 실행한 계정 자신을 주면 거절한다. 그래서 `claude` 계정을 바꾸거나 지울 때는 `ubuntu` 같은 다른 계정에서 실행한다.
- 회수: 서버에서 `sudo bash add-admin.sh --user claude --remove`(키를 지우고 계정을 만료시켜 접속부터 막은 뒤, 로그인 세션과 그 계정이 sudo로 띄운 프로세스까지 끝내고 sudo 권한·계정·홈을 지운다). 내 컴퓨터에서는 키 두 파일,
  `~/.ssh/config`의 `korleaguer-admin` 묶음, 작업 폴더 `.claude/settings.local.json`의 허용 규칙을 지운다.

## DB 계정

API는 DB 계정을 둘 쓴다(2026-12-06).

- `korleaguer_app`: API가 평소 쿼리에 쓴다. 데이터 읽기·추가·수정·삭제(`SELECT, INSERT, UPDATE, DELETE`)만 되고 표 구조는 바꾸지 못한다.
  비밀번호는 `mysql.env`의 `MYSQL_APP_PASSWORD`와 `api.env`의 `SPRING_DATASOURCE_PASSWORD`(같은 값).
- `korleaguer`: API가 뜰 때 Flyway가 표 구조를 바꾸는 데만 쓴다(`compose.yaml`의 `SPRING_FLYWAY_USER`).
  비밀번호는 `mysql.env`의 `MYSQL_PASSWORD`와 `api.env`의 `SPRING_FLYWAY_PASSWORD`(같은 값).
- 백업·알람·복원은 root를 쓴다.

새 서버는 MySQL이 빈 볼륨에서 처음 뜰 때 `mysql-init-app-user.sh`가 `korleaguer_app`을 만든다.
이 계정이 없던 서버(2026-12-06 전에 만든 DB)는 한 번만 이렇게 만든다. 배포 잠금을 잡고, 비밀번호는 화면에 찍지 않는다.

```bash
sudo -iu deploy
cd /srv/korleaguer
exec 9> .deploy.lock && flock 9
app_pw="$(openssl rand -hex 24)"
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot' <<SQL
CREATE USER IF NOT EXISTS 'korleaguer_app'@'%' IDENTIFIED BY '${app_pw}';
GRANT SELECT, INSERT, UPDATE, DELETE ON korleaguer.* TO 'korleaguer_app'@'%';
SQL
old_pw="$(grep '^SPRING_DATASOURCE_PASSWORD=' api.env | cut -d= -f2-)"
printf 'MYSQL_APP_PASSWORD=%s\n' "$app_pw" >> mysql.env
sed -i "s/^SPRING_DATASOURCE_PASSWORD=.*/SPRING_DATASOURCE_PASSWORD=${app_pw}/" api.env
printf 'SPRING_FLYWAY_PASSWORD=%s\n' "$old_pw" >> api.env
exec 9>&-
```

그다음 새 `compose.yaml`을 넣고(`server-setup.sh` 다시 실행) API를 다시 배포한다. 다음 배포 때 MySQL 컨테이너가 새 설정으로 다시 만들어진다(수십 초 끊김).

## 백업·복원

```bash
sudo -iu deploy
cd /srv/korleaguer
korleaguer-backup manual                           # 지금 백업
gunzip -c backups/korleaguer-…-before-sha-1a2b3c4.sql.gz \
  | docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE"'
```

백업은 서버 안에만 있으니 외장 디스크·클라우드로도 복사해 두는 것을 권한다.

## 느린 쿼리 보기

MySQL은 0.2초 넘게 걸린 쿼리를 볼륨 안 `/var/lib/mysql/slow.log`에 남긴다. 설정은 `compose.yaml`의 mysql `command`다.

```bash
sudo -iu deploy
cd /srv/korleaguer
docker compose exec mysql tail -n 50 /var/lib/mysql/slow.log
docker compose exec mysql sh -c ': > /var/lib/mysql/slow.log'   # 비우기(파일을 굴리지 않으므로 커지면 비운다)
```

쿼리 종류별 횟수·시간은 `performance_schema.events_statements_summary_by_digest`에 있다. 쿼리 모양(`DIGEST_TEXT`, 값을 `?`로 바꾼 글)은 4,096바이트까지 보고 가르므로 긴 JPA 쿼리가 섞이지 않는다. 실제 값이 든 예시(`QUERY_SAMPLE_TEXT`)는 지금처럼 1,024바이트에서 잘린다. 종류는 2,000개까지 센다. MySQL을 다시 띄우면 0부터 다시 센다.

## 로그인 키(카카오·구글)

로그인은 공급자 키가 있어야 켜진다(이슈 #514). 키가 없으면 로그인 주소가 없고 나머지는 그대로 돈다. 키는 사용자가 공급자 콘솔에서 받아 서버 `api.env`에 직접 넣는다(대화·저장소에 옮기지 않는다). 넣은 뒤 API를 다시 배포해야 읽는다.

```
KORLEAGUER_LOGIN_BASE_URL=https://pigeon.ddns.net
KORLEAGUER_LOGIN_KAKAO_CLIENT_ID=...       # 카카오 REST API 키
KORLEAGUER_LOGIN_KAKAO_CLIENT_SECRET=...   # 카카오 로그인 보안의 Client Secret(켜 둔다)
KORLEAGUER_LOGIN_GOOGLE_CLIENT_ID=...
KORLEAGUER_LOGIN_GOOGLE_CLIENT_SECRET=...
KORLEAGUER_LOGIN_KAKAO_ADMIN_KEY=...      # 카카오 앱 키의 어드민 키. 탈퇴한 사람의 앱 연결 끊기에만 쓴다(#522)
```

- 키만 넣고 비밀 값을 비우면 API가 뜨지 않는다(설정 실수를 바로 알게). 그러면 배포 스크립트가 옛 자리를 그대로 둔다.
- 어드민 키가 없으면 탈퇴는 되지만 카카오 앱 연결이 남고 경고 로그(`withdraw: kakao admin key is not set`)가 남는다. 카카오 정책은 탈퇴 때 연결 끊기를 요구하므로 웹에 탈퇴 화면을 열기 전에 넣는다. 어드민 키는 모든 권한을 가진 키라 서버 밖(웹·앱)에 두지 않는다.
- 공급자 콘솔의 돌아올 주소: `https://pigeon.ddns.net/login/oauth2/code/kakao`, `.../google`.
- 바깥에서는 Caddy가 로그인 시작 주소(`/oauth2/authorization/*`)와 돌아올 주소(`/login/oauth2/code/*`)만 API로 보낸다(#518). 나머지 API 주소는 지금처럼 밖에 열지 않는다(웹만 안쪽 `caddy:8080`으로 부른다). 두 주소도 끝이 공급자 이름(영문 소문자) 하나인 모양만 보내고, `;`·`..`·퍼센트로 쓴 글자·겹친 빗금이 든 변형은 Caddy가 400으로 끊는다(#542).

## AI 요약 자격 증명(Claude)

기사 요약, 행선지 구단 고르기, 이야기 이름 붙이기, 하이라이트 제목 번역은 Claude에 묻는다. 서버 `api.env`에 아래 둘 중 하나가 있어야 켜지고, 둘 다 없으면 이 네 기능만 꺼진다(나머지는 그대로 돈다). 값은 사용자가 직접 넣는다(대화·저장소에 옮기지 않는다). 넣은 뒤 API를 다시 배포해야 읽는다.

**로그인 토큰을 넣기 전에** 서버의 `/srv/korleaguer/compose.yaml`에서 API 컨테이너 상한(`x-api`의 `mem_limit`)이 1280MB인지 먼저 본다. 이 파일은 배포 때 바뀌지 않아서 직접 넣어야 한다(아래 "서버 설정 파일이 바뀌면"). 옛 상한(768MB)인 채로 토큰을 넣으면 CLI가 돌 때 메모리가 모자라 API가 죽을 수 있다.

| 변수 | 무엇 | 쓰는 것 |
|---|---|---|
| `CLAUDE_CODE_OAUTH_TOKEN` | Claude Code 로그인 토큰. 내 컴퓨터 터미널에서 `claude setup-token`으로 만든다(1년짜리) | 구독의 사용 한도 |
| `ANTHROPIC_API_KEY` | Claude Console에서 만든 API 키 | API 크레딧 |

- **고르는 순서:** 로그인 토큰이 있으면 Claude Code CLI로 묻는다(API 키가 함께 있어도). 토큰이 있는데 이미지에 `claude` 명령이 없으면 오류 로그를 남기고 API 키로 묻는다. 어느 쪽인지는 시작 로그 `news: article summaries are on, asking through ClaudeCli`(또는 `ClaudeApi`)로 안다.
- **로그인 토큰으로 물을 때 도는 것:** 요청마다 `claude -p` 프로세스를 하나 띄운다(`news.ClaudeCli`). 한 번에 하나만 돌고 150~200MB를 쓴다(API 컨테이너 상한이 1280MB인 이유, `compose.yaml`. 리눅스 arm64 이미지에서 상한 160MB로도 돌았다). 기사 본문은 믿을 수 없는 글이라 CLI의 도구·MCP·설정 파일·명령과 파일 언급(`@경로`를 그 파일의 내용으로 펼치기)을 모두 끄고, 서버의 다른 환경 변수(DB 비밀번호 등)는 CLI에 넘기지 않는다. Claude Code는 요약 모델(`claude-haiku-5-5`)의 생각(thinking)을 끌 수 없어서, API로 물을 때와 달리 모델이 답하기 전에 생각할 수 있다. 그만큼 느리고 사용량이 더 든다(Mac에서 실제 기사로 잰 값: 요약 한 건 2~10초에 출력 240~2,300토큰이고 생각한 기사에서는 그 대부분이 생각이다. 제목 번역 한 건은 1초에 출력 10토큰 안팎이다. 2026-12-23).
- **한계:** 구독 사용 한도를 내가 쓰는 Claude Code와 나눠 쓴다. 한도에 걸리면 그 차례를 쉬고 다음 차례에 다시 한다. 행선지 고르기는 밀린 기사가 많으면 한 차례에 120건까지 묻는데, 건마다 프로세스를 띄우므로 API로 물을 때보다 오래 걸린다(Mac에서 건당 1.6초). 토큰이 거절되면(만료, 로그아웃, 구독 중단이나 결제 밀림) 오류 로그 `Claude Code rejected CLAUDE_CODE_OAUTH_TOKEN`을 남기고 그 기능을 쉰 뒤 한 시간에 한 번 다시 묻는다. 같은 토큰이 다시 되면 API를 다시 띄우지 않아도 저절로 켜지고 `credentials are accepted again` 로그가 남는다. 이어지는 거절은 경고 로그로만 남아 알람이 되풀이되지 않는다. 토큰을 새로 바꿨으면 전처럼 다시 배포해야 읽는다. 토큰은 1년 뒤 만료되므로 그 전에 새로 만들어 넣는다.
- **API 키로 바꿀 때:** 개인 운영 규모에서 쓰는 방법이다. Anthropic은 서비스를 만드는 개발자에게 API 키를 안내하므로, 규모가 커지면 API 키로 바꾼다. `api.env`에서 토큰 줄을 지우고 `ANTHROPIC_API_KEY`를 넣은 뒤 다시 배포한다. 요약 판(`prompt_version`)이 같아서 다시 요약하지 않는다.
- **CLI 판 올리기:** `Dockerfile`의 `CLAUDE_CODE_VERSION`을 바꾼다(`apt-cache madison claude-code`로 있는 판을 본다). 그 판에서 `ClaudeCli`가 넘기는 옵션이 그대로 있는지, 출력이 `client/src/test/resources/claude-cli/`의 모양과 같은지 확인한다. CLI가 스스로 다시 묻는 말(`ClaudeCli`의 `OVER_LIMIT`, `NO_TEXT`, `DISCONNECTED`)이 그대로인지도 본다. 그리고 새 이미지에서 `ClaudeCli`와 같은 환경 변수로 `@system-prompt.txt`가 든 글을 물어, 모델에 간 요청에 그 파일의 내용이 실리지 않는지 확인한다(가짜 API를 띄우고 `ANTHROPIC_BASE_URL`로 돌린다. 도구를 모두 꺼도 `CLAUDE_CODE_DISABLE_ATTACHMENTS`가 듣지 않으면 서버의 파일이 기사 본문을 통해 새어 나간다). `-p`의 기본 동작이 `--bare`로 바뀐 판은 로그인 토큰을 읽지 않으므로 올리지 않는다.

## 관리자 지정

웹 관리자 화면(`/admin`)과 관리자 API(`/api/admin/**`)는 계정의 역할(`account.role`)이 `ADMIN`인 사람만 쓴다(#526). 처음 관리자는 화면으로 정할 수 없어 DB에서 정한다. 역할은 요청마다 DB에서 읽으므로 바꾸면 다시 로그인하지 않아도 다음 요청부터 바로 적용된다.

1. 운영 사이트에서 관리자로 쓸 카카오·구글 계정으로 로그인한다.
2. 서버에서 방금 로그인한 계정을 찾는다. 시각은 UTC다. 이름·이메일은 받지 않으므로 `last_login_at`이 방금인 줄로 알아본다.

```bash
sudo -iu deploy
cd /srv/korleaguer
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE"' \
  <<< "select id, provider, created_at, last_login_at, role from account order by last_login_at desc limit 3;"
```

3. 그 줄의 `id`로 관리자로 정한다(`<id>`를 바꾼다).

```bash
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot "$MYSQL_DATABASE"' \
  <<< "update account set role = 'ADMIN' where id = <id>;"
```

- 관리자에서 빼려면 같은 문장에 `role = 'USER'`를 쓴다.
- 관리자가 바꾸는 요청(GET이 아닌 것)은 모두 `admin_audit` 표에 남는다(누가·언제·무엇·결과). 보기: `select * from admin_audit order by created_at desc limit 20;`
- 로컬 개발에서는 local 프로필이 관리자 계정을 만들어 두고, `http://localhost:8080/dev/login/admin`을 열면 그 계정으로 로그인해 `http://localhost:3000/admin`으로 간다(이 컴퓨터 안에서 온 요청만, 운영에는 이 주소가 없다).

## 관리용 API

API는 밖에 열려 있지 않다. 서버에 SSH로 들어가 컨테이너 안에서 부른다(토큰은 `api.env`의 `KORLEAGUER_ADMIN_TOKEN`).

```bash
sudo -iu deploy
cd /srv/korleaguer
docker compose exec api sh -c 'curl -s -X POST -H "X-Admin-Token: $KORLEAGUER_ADMIN_TOKEN" http://localhost:8080/admin/ingest/players'
```

## 접근 기록(방문 수 세기)

Caddy가 밖에서 오는 요청(웹 페이지 요청)을 JSON 한 줄씩 `/srv/korleaguer/logs/access.log`(컨테이너 안 `/var/log/caddy`)에 남긴다. 2026-11-19부터. 설정은 `Caddyfile`의 `log` 블록이다.

- **개인정보:** IP는 IPv4 /24(`1.2.3.0`)·IPv6 /48까지만 남긴다(`remote_ip`·`client_ip`). 원래 IP·포트·쿠키·Authorization·`X-Forwarded-For`·`Accept*`·`Sec-*`·응답 머리글은 지운다. 남기는 것은 시각, 마스킹한 IP, 방법·주소(쿼리 포함, 단 로그인에서 돌아오는 주소의 `code`·`state`와 앱 로그인 마무리 주소의 `verifier`는 `REDACTED`로 바꾼다)·호스트, `User-Agent`·`Next-Router-Prefetch`, 상태·크기·걸린 시간이다. 저장소가 공개이므로 기록 파일·실제 IP는 커밋하지 않는다. 지우는 머리글은 목록(denylist)이라 새 프록시·CDN을 앞에 두면 그 IP 머리글도 `Caddyfile`에 더해야 한다.
- **정적 파일 제외:** `/_next/static/*`, `/_next/image*`, `/healthz`, js·css·이미지·글꼴 확장자는 기록하지 않는다.
- **굴리기·보관:** 10MiB가 되면 새 파일로 굴리고 옛것은 gzip(`access-<시각>.log.gz`). 90일(`roll_keep_for 2160h`)이 지난 굴려진 파일과 60개를 넘은 것은 지운다. 파일 하나는 굴러야만 지워지므로 하루 요청이 적으면 현재 파일에 90일보다 오래된 줄이 남을 수 있다.
- **세기:** 서버에서 `sudo python3 - --date 2026-11-19 < tools/access-report/access-report.py`(스크립트를 표준입력으로 넘긴다). 경로별 방문 수, 순방문자(마스킹 IP+User-Agent 해시), 앱 비율(`KORLeaguerApp`), 봇·미리 받기 제외 수를 표로 낸다. 자세한 옵션은 스크립트 맨 위 설명.
- **한계:** 순방문자는 쿠키 없이 센 추정이다(같은 /24 안의 같은 기종은 한 명으로, 와이파이↔데이터를 오가는 사람은 두 명으로 센다). Next가 이미 미리 받아 둔 화면으로 이동하면 요청이 따로 없어 그 방문은 빠질 수 있다.
- **처음 켜기·바꾼 뒤 반영:** 아래 "서버 설정 파일이 바뀌면"과 같다. `logs/` 폴더가 있어야 하므로(`server-setup.sh`가 만든다) 그것만 반영할 때는 deploy 폴더를 서버로 복사한 뒤
  ```bash
  sudo install -d -m 755 -o deploy -g deploy /srv/korleaguer/logs
  sudo install -m 640 -o deploy -g deploy compose.yaml Caddyfile /srv/korleaguer/
  sudo -u deploy bash -c 'cd /srv/korleaguer && docker compose up -d caddy'
  ```
  `compose.yaml`이 바뀌어 caddy가 새로 만들어지며(Caddyfile도 그때 다시 읽는다, 따로 restart 하지 않는다) 몇 초 끊긴다(인증서는 볼륨에 남는다).

## 로그 모아 보기(VictoriaLogs)

2026-12-02부터 API·웹·Caddy·MySQL 로그를 서버 안 VictoriaLogs에 모아 한 화면에서 기간·서비스·레벨·내용으로 찾는다. 로그는 서버 밖으로 나가지 않는다.

- **모으는 것:** 컨테이너 로그(Docker가 쓰는 파일)와 Caddy 접근 기록(`logs/access.log`). 수집기(`otel-collector`, 설정 `otelcol.yaml`)가 읽어 보낸다.
  - 서비스 이름(`service.name`)은 `api`·`web`·`caddy`·`mysql`·`caddy-access`다. blue·green 자리는 `deploy.slot` 칸에 있다.
  - API 로그는 JSON(ECS)이라 레벨·클래스(`log.logger`)·스레드·예외(`error.type`·`error.message`·`error.stack_trace`)가 칸으로 나뉜다. 스택 트레이스는 한 건에 들어 있다.
  - JSON이 아닌 로그의 스택 트레이스(탭, `    at `, `Caused by:`로 시작하는 줄)는 앞 줄에 붙여 한 건으로 묶는다.
  - 레벨은 `severity_text`(`INFO`·`WARN`·`ERROR` 등)로 찾는다. 웹처럼 레벨이 없는 로그는 `Unspecified`이고, 표준 에러로 나온 줄은 `stream:stderr`다.
  - 수집기·VictoriaLogs 자신의 로그는 모으지 않는다(compose의 `x-logging-unnamed`).
- **보관:** 30일 또는 2GB 중 먼저 닿는 쪽에서 오래된 것부터 지운다(`compose.yaml`의 `-retentionPeriod`·`-retention.maxDiskSpaceUsageBytes`). 그 밖의 사본은 그대로다: Docker 로그(컨테이너마다 30MB), `container-logs/`(30일), `logs/access.log`(90일).
- **보는 법:** 인터넷에 열지 않는다. 서버의 127.0.0.1:9428에만 열려 있어 내 컴퓨터에서 SSH 터널로 연다.

```bash
ssh -N -L 9428:127.0.0.1:9428 내계정@pigeon.ddns.net     # 이 창은 열어 둔다
```

  그다음 브라우저로 http://localhost:9428/select/vmui/ 를 연다. 찾는 말(LogsQL) 예:

```
service.name:api severity_text:ERROR                       # API 에러
service.name:api error.type:*                              # 예외가 붙은 API 로그(스택 트레이스 포함)
service.name:api log.logger:~"ingest"                      # 수집 쪽 로그
_time:1h service.name:web stream:stderr                    # 최근 1시간 웹의 표준 에러
service.name:caddy-access status:>=500                     # 500대로 답한 요청
service.name:caddy-access | stats by (request.uri) count() n | sort by (n desc) | limit 20   # 많이 들어온 주소
```

  터미널에서는 `curl -s http://localhost:9428/select/logsql/query --data-urlencode 'query=service.name:api severity_text:ERROR'`(줄마다 JSON).
- **자원:** VictoriaLogs 메모리 상한 384MB, 수집기 192MB(로컬 시험에서 각각 약 20MB·70MB). 데이터는 볼륨 `victorialogs_data`, 수집기가 어디까지 읽었는지와 못 보낸 로그는 `otelcol_data`에 있다. 그래서 수집기나 VictoriaLogs를 다시 띄워도 줄이 빠지거나 두 번 들어가지 않는다.
- **멈추거나 지우기:** `docker compose stop otel-collector victorialogs`. 모은 로그까지 지우려면 `docker compose rm -sf victorialogs && docker volume rm korleaguer_victorialogs_data`.
- **나중에 바꿀 때:** 수집기는 OpenTelemetry 표준 꼴로 보낸다. 다른 저장소(Loki, ClickHouse 등)로 옮기면 `otelcol.yaml`의 `exporters` 주소만 바꾼다.

## 지표 보기(장애 때)

API는 실행 지표를 `/actuator/metrics`로 보여 준다(2026-12부터). 숫자만 나오고, API 포트는 도커 망 밖으로 열려 있지 않아 서버 안에서만 본다.

```bash
sudo -iu deploy
cd /srv/korleaguer
api=korleaguer-api-$(grep '^API_LIVE=' .env | cut -d= -f2)
m() { docker exec "$api" curl -s "localhost:8080/actuator/metrics/$1"; echo; }
m hikaricp.connections.pending        # DB 커넥션을 기다리는 요청 수. 0보다 크면 커넥션이 모자라다
m 'cache.gets?tag=result:hit'         # 캐시 적중 수. result:miss와 비교해 적중률을 본다(서버가 뜬 뒤부터 센다)
m 'cache.gets?tag=cache:home&tag=result:miss'   # 캐시 하나만
m jvm.memory.used                     # JVM 메모리
docker exec "$api" curl -s localhost:8080/actuator/metrics   # 볼 수 있는 지표 이름 목록
docker exec "$api" curl -s localhost:8080/actuator/info      # 지금 도는 커밋(build.commit)과 빌드 정보
```

숫자는 서버가 뜬 뒤부터 센다. 배포하면 처음부터 다시 센다.

## 알람

`korleaguer-alert`가 5분마다(cron, deploy 계정) 서버를 점검하고, 문제가 생기면 한 번 알리고 나으면 '복구'를 한 번 알린다(2026-12부터, #480).

| 수준 | 언제 | 근거 |
|---|---|---|
| 심각(소리 켬) | 지금 받는 API·웹 컨테이너가 두 번 연속(10분) healthy가 아님 | 배포 중 잠깐 흔들리는 것은 넘긴다 |
| 심각 | 공개 주소 `/healthz`가 두 번 연속 ok를 주지 않음 | Caddy·공유기·인터넷까지 본다 |
| 심각 | 가장 최근 수집이 BLOCKED(MLB가 거절) | 11-10~12-03에 0번. 한 번이어도 요청 예절 문제다 |
| 심각 | 가장 최근 수집 둘이 모두 FAILED | 같은 기간 실패 1번, 연속 실패 0번 |
| 심각 | RUNNING인 채 1시간 넘은 수집(최근 하루 안) | 잠금이 안 풀리면 그 뒤 수집이 모두 막힌다 |
| 심각 | DB 점검 쿼리가 두 번 연속 실패 | |
| 심각 | HTTPS 인증서 만료까지 3일 아래 | 사이트가 HSTS를 내보내(korleaguer-web#544) 만료되면 방문자가 경고를 넘겨 들어올 수 없다 |
| 경고(조용히) | 최근 6시간에 요약을 포기한 기사 3건 이상(6시간에 한 번) | 같은 기간 11-28 하루(13건)뿐 |
| 경고 | API 오류 로그나 사진 받기 실패 로그(최근 10분, 한 시간에 한 번) | 수집 실패 로그는 위에서 따로 알려 뺀다 |
| 경고 | HTTPS 인증서 만료까지 14일 아래(#554) | Caddy는 만료 30일쯤 전에 갱신하므로 갱신이 2주 넘게 실패했다는 뜻이다. 문턱은 `alert.env`에 `CERT_WARN_DAYS=`·`CERT_URGENT_DAYS=`로 바꾼다 |

- 비시즌의 '수집 0건'은 정상이라 보지 않는다. 할 일이 없던 수집은 기록을 지우므로 '마지막 성공 뒤 시간'도 보지 않는다.
- 서버 자체가 꺼지거나 인터넷이 끊기면 이 스크립트도 못 보낸다. 그때는 알람이 오지 않는다.
- 수집 '복구'는 그 뒤 할 일이 있는 수집이 성공해야 온다. 할 일이 없던 수집은 기록을 지우므로, 비시즌에는 차단이 풀린 뒤에도 복구 알림이 늦을 수 있다.
- **받을 곳:** `/srv/korleaguer/alert.env`(deploy 소유, 600, 저장소에 넣지 않음). 없으면 보내지 않고 `logs/alert.log`에만 남긴다.

```bash
# 셋 중 하나
ALERT_CHANNEL=ntfy      NTFY_URL=https://ntfy.sh/<아무도 모를 긴 이름>
ALERT_CHANNEL=telegram  TELEGRAM_BOT_TOKEN=…  TELEGRAM_CHAT_ID=…
ALERT_CHANNEL=slack     SLACK_WEBHOOK_URL=https://hooks.slack.com/services/…
```

- **바꾼 뒤 시험:** `sudo -u deploy korleaguer-alert --test`(심각·경고 시험 알림 하나씩)
- **기록:** `logs/alert.log`(문제가 있을 때만 줄이 생긴다), 상태 `alert-state/`(파일을 지우면 다음 점검에서 처음부터 센다)
- **잠깐 끄기:** `sudo mv /etc/cron.d/korleaguer-alert /root/`(되돌리려면 다시 옮긴다)

## 알아 둘 것

- **DB 구조를 바꾸는 배포:** 새 API가 Flyway로 DB를 바꾸는 동안 옛 API도 잠깐 같이 돈다. 그래서 바뀐 구조가 옛 코드에서도 돌아가게 한다(열·표 추가는 먼저, 지우기는 다음 배포에서).
- **API가 겹쳐 뜨는 동안:** 새 자리가 뜨고 데워지는 1~3분 동안 두 API가 함께 떠 있어 수집이 한 번 겹칠 수 있다(요청은 옛 자리만 받는다). 같은 경기·기록은 DB의 유일 제약이 막고, 실패한 수집은 다음 실행(12분 뒤)에 다시 한다.
- **서버 설정 파일이 바뀌면**(`compose.yaml`, `Caddyfile`, `otelcol.yaml`, 스크립트): 이 폴더를 서버에 다시 복사하고 `server-setup.sh`를 다시 실행한 뒤,
  deploy 계정으로 `cd /srv/korleaguer && docker compose up -d caddy mysql victorialogs otel-collector && docker compose restart caddy`
  (`otelcol.yaml`만 바꿨으면 `docker compose restart otel-collector`).
  배포 스크립트도 배포 때마다 caddy·mysql에 `docker compose up -d`를 하므로, 두 컨테이너의 설정이 바뀌었으면 배포를 기다리지 말고 한가한 시각에 직접 반영한다(mysql이 수십 초 끊긴다)
  (Caddy는 시작할 때만 Caddyfile을 읽어서, 설정이 같으면 `up`만으로는 다시 읽지 않는다).
- **서버 OS 업데이트:** 보안 패키지는 자동으로 깔린다. 남은 것은 손으로 한다.
  - 커널 등으로 `/var/run/reboot-required`가 생기면 진행 중인 배포가 없을 때 재부팅한다(`sudo systemctl reboot`). 라즈베리파이에서 사이트가 4분쯤 끊기고, 부팅 직후 1~2분은 web이 unhealthy였다가 healthy가 된다.
  - Docker 패키지(`docker-ce`·`containerd.io` 등)는 배포 잠금을 잡고 올린다: `sudo flock -w 600 /srv/korleaguer/.deploy.lock apt-get install --only-upgrade docker-ce docker-ce-cli docker-ce-rootless-extras containerd.io docker-buildx-plugin docker-compose-plugin`. live-restore라 컨테이너는 멈추지 않는다.
  - 한꺼번에 많이 올릴 때(`apt full-upgrade`)는 40분쯤 걸리므로 SSH가 끊겨도 계속되게 `sudo systemd-run --unit=apt-upgrade --wait …`로 돌린다.
- **Docker 설정(`/etc/docker/daemon.json`)을 바꿀 때:** `sudo systemctl restart docker` 대신 `sudo systemctl reload docker`를 쓴다.
  live-restore 같은 값은 reload로 컨테이너를 끄지 않고 적용된다. 로그 기본값처럼 reload로 안 바뀌는 값은 다음 Docker 재시작 때 적용되고,
  그때도 live-restore가 켜져 있으면 컨테이너는 그대로 돈다.
- **No-IP 무료 주소**는 30일마다 확인하지 않으면 만료된다.
- **GHCR:** 지금은 컨테이너 이미지 저장·전송이 무료다(바뀌면 1개월 전에 알려 준다). 오래된 이미지는 GitHub 조직의 Packages에서 지울 수 있다.
