-- user 서비스 (MySQL fqs) 수동 마이그레이션
-- 이유: 이메일 unique 제약 추가, role 을 숫자(ordinal) 대신 문자열로 저장
-- hbm2ddl.auto=update 는 기존 컬럼 타입을 바꾸지 않아서, 이미 테이블이 있는 로컬 DB 는 아래를 한 번 실행해요.
-- 로컬 데이터를 버려도 되면 p_single, p_group 테이블을 지우고 서비스를 다시 띄우는 게 더 간단해요.

-- 1) 중복 이메일이 있는지 먼저 확인 (결과가 있으면 정리한 뒤 진행)
SELECT email, COUNT(*) FROM p_group  GROUP BY email HAVING COUNT(*) > 1;
SELECT email, COUNT(*) FROM p_single GROUP BY email HAVING COUNT(*) > 1;

-- 2) role: 0 -> ROOT, 1 -> IAM (UserRoleEnum 선언 순서)
ALTER TABLE p_group  MODIFY role VARCHAR(20);
ALTER TABLE p_single MODIFY role VARCHAR(20);
UPDATE p_group  SET role = CASE role WHEN '0' THEN 'ROOT' WHEN '1' THEN 'IAM' ELSE role END;
UPDATE p_single SET role = CASE role WHEN '0' THEN 'ROOT' WHEN '1' THEN 'IAM' ELSE role END;

-- 3) 이메일 unique
ALTER TABLE p_group  ADD CONSTRAINT uk_p_group_email  UNIQUE (email);
ALTER TABLE p_single ADD CONSTRAINT uk_p_single_email UNIQUE (email);
