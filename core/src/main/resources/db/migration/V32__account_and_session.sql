-- 로그인 계정과 로그인 세션(이슈 #514). 새 표만 만들어 블루-그린 배포 중 옛 API와 겹쳐도 안전하다(옛 API는 이 표를 모른다).

-- 계정: 카카오·구글 로그인 한 번에 한 줄. 이름·이메일·사진은 받지 않고 공급자가 주는 회원번호(OpenID Connect의 sub)만 둔다.
-- provider: KAKAO · GOOGLE(domain.Account.Provider 이름). 같은 사람이 다른 공급자로 들어오면 다른 계정이다.
-- 시각은 UTC.
create table account (
    id               bigint       not null auto_increment primary key,
    provider         varchar(10)  not null,
    provider_subject varchar(255) not null,
    created_at       datetime(6)  not null,
    last_login_at    datetime(6)  not null,
    constraint uk_account_provider_subject unique (provider, provider_subject)
);

-- 로그인 세션(Spring Session JDBC). 서버가 바뀌어도(배포) 로그인이 유지되게 메모리가 아니라 DB에 둔다.
-- Spring Session이 주는 MySQL 스키마(spring-session-jdbc의 schema-mysql.sql) 그대로이고, H2에서도 돌게 ENGINE·ROW_FORMAT만 뺐다.
-- 표 이름은 Spring Session이 쓰는 대문자 그대로 둔다(운영 MySQL은 표 이름의 대소문자를 가린다).
create table SPRING_SESSION (
    PRIMARY_ID            char(36)     not null,
    SESSION_ID            char(36)     not null,
    CREATION_TIME         bigint       not null,
    LAST_ACCESS_TIME      bigint       not null,
    MAX_INACTIVE_INTERVAL int          not null,
    EXPIRY_TIME           bigint       not null,
    PRINCIPAL_NAME        varchar(100),
    constraint SPRING_SESSION_PK primary key (PRIMARY_ID)
);

create unique index SPRING_SESSION_IX1 on SPRING_SESSION (SESSION_ID);
create index SPRING_SESSION_IX2 on SPRING_SESSION (EXPIRY_TIME);
create index SPRING_SESSION_IX3 on SPRING_SESSION (PRINCIPAL_NAME);

create table SPRING_SESSION_ATTRIBUTES (
    SESSION_PRIMARY_ID char(36)     not null,
    ATTRIBUTE_NAME     varchar(200) not null,
    ATTRIBUTE_BYTES    blob         not null,
    constraint SPRING_SESSION_ATTRIBUTES_PK primary key (SESSION_PRIMARY_ID, ATTRIBUTE_NAME),
    constraint SPRING_SESSION_ATTRIBUTES_FK foreign key (SESSION_PRIMARY_ID) references SPRING_SESSION (PRIMARY_ID) on delete cascade
);
