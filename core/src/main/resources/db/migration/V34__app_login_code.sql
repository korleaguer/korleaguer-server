-- 앱 로그인을 웹뷰로 넘기는 한 번 쓰는 코드(이슈 #524). 앱은 시스템 로그인 창에서 로그인하고, 그 창의 쿠키는 웹뷰와 나뉘어 있다.
-- 그래서 로그인이 끝나면 이 코드를 korleaguer://auth?code=… 로 앱에 넘기고, 웹뷰가 웹 서버를 거쳐 코드를 로그인 세션으로 바꾼다.
-- 코드 자체는 두지 않고 SHA-256(16진 64자)만 둔다. 60초 뒤 만료(expires_at, UTC)이고, 한 번 바꾸면 지운다.
-- 계정을 지우면(탈퇴) 함께 지워진다. 새 표만 만들어 블루-그린 배포 중 옛 API와 겹쳐도 안전하다.
create table app_login_code (
    code_hash  varchar(64) not null primary key,
    account_id bigint      not null,
    expires_at datetime(6) not null,
    constraint fk_app_login_code_account foreign key (account_id) references account (id) on delete cascade
);

create index ix_app_login_code_expires_at on app_login_code (expires_at);
