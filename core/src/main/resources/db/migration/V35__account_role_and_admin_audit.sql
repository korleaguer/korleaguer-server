-- 관리자(이슈 #526). V34는 앱 로그인 코드(korleaguer-server#525)가 쓴다. 그 PR이 먼저 병합돼야 순서가 맞는다.
-- 블루-그린 배포 중 옛 API와 겹쳐도 안전하다: 옛 API는 role 칸과 admin_audit 표를 모르고, role에는 기본값이 있다.

-- 계정의 역할: USER(기본) · ADMIN(domain.Account.Role 이름). 서버가 요청마다 이 칸을 읽어 관리자인지 본다(세션에는 계정 번호만 둔다).
-- 처음 관리자는 운영 DB에서 SQL 한 줄로 지정한다(deploy/README.md '관리자 지정').
alter table account add column role varchar(10) not null default 'USER';

-- 관리자 작업 기록: /api/admin/**로 들어온 바꾸는 요청(GET·HEAD·OPTIONS가 아닌 것) 한 번에 한 줄.
-- account_id는 계정이 지워져도 기록이 남게 외래 키를 걸지 않는다. path는 쿼리 문자열까지, 500자에서 자른다.
-- detail은 컨트롤러가 사람이 읽을 설명(예: 기사 123 숨김)을 붙였을 때만 있다. 시각은 UTC.
create table admin_audit (
    id         bigint       not null auto_increment primary key,
    account_id bigint       not null,
    created_at datetime(6)  not null,
    method     varchar(10)  not null,
    path       varchar(500) not null,
    status     int          not null,
    detail     varchar(500)
);

create index ix_admin_audit_created_at on admin_audit (created_at);
