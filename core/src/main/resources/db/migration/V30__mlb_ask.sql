-- 수집기가 MLB에 무엇을 어떤 열쇠로 언제 물었는지(이슈 #460). 같은 날(UTC) 같은 것을 다시 묻지 않으려고 둔다.
-- 전에는 수집기 필드(메모리)에 두어, 서버를 다시 띄우면(배포마다) 같은 날 다시 물었다.
-- 받은 값을 저장하는 경우는 그 표의 fetched_at이 이미 '받았음' 표시다. 여기에는 남는 줄이 없는 경우
-- (아직 발표 전·값이 비어 옴·실패)와 저장할 줄이 없는 요청(앞 일정 보기)을 적는다.
-- subject: 무엇을 물었나(domain.MlbAsk.Subject 이름), ask_key: 그 안의 열쇠(시즌, MLB 선수 번호, '시즌 단계' 등. 없으면 빈 글자),
-- asked_at: 마지막으로 물은 시각(UTC). (subject, ask_key)마다 한 줄을 덮어쓴다. 줄 수는 수십 줄에서 늘지 않는다.
-- 새 표 하나라 블루-그린 배포 중 옛 API와 겹쳐도 안전하다(옛 API는 이 표를 모른다).
create table mlb_ask (
    id       bigint      not null auto_increment primary key,
    subject  varchar(40) not null,
    ask_key  varchar(40) not null,
    asked_at datetime(6) not null,
    constraint uk_mlb_ask unique (subject, ask_key)
);
