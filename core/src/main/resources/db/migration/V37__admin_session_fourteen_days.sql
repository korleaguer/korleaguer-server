-- 관리자 세션 줄이기(이슈 #551). 관리자 계정이 90일로 로그인해 둔 세션을 14일(1,209,600초)로 줄인다.
-- 마지막으로 쓴 때부터 다시 세므로, 이미 14일 넘게 쉰 세션은 끝난 세션이 되어 정리 작업이 지운다.
-- 줄이지 않으면 그런 세션이 관리자 주소를 한 번은 통과한다(서버가 세션을 읽으면서 '마지막으로 쓴 때'를 지금으로 바꾼 뒤에야 줄이기 때문이다).
-- 이 배포 뒤의 로그인은 서버가 14일로 만든다(member.AccountSession). 표 구조는 그대로라 블루-그린 배포 중 옛 API와 겹쳐도 안전하다.
-- PRINCIPAL_NAME은 계정 번호를 글자로 적은 것이다(로그인 전 세션은 null). 글자끼리 견주면 MySQL에서 정렬 규칙이 어긋날 수 있어 숫자로 바꿔 견준다.
update SPRING_SESSION
set MAX_INACTIVE_INTERVAL = 1209600,
    EXPIRY_TIME = LAST_ACCESS_TIME + 1209600000
where MAX_INACTIVE_INTERVAL > 1209600
  and cast(PRINCIPAL_NAME as decimal(20)) in (select id from account where role = 'ADMIN');
