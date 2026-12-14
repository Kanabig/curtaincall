-- 공연 정보를 걷어낸다. 공연 회차는 닫기 절차 없이 지운다. reservation의 재고와 queue의 설정은 정리하지 않는다.
DELETE FROM session WHERE performance_id IS NOT NULL;

ALTER TABLE session
    DROP FOREIGN KEY fk_session_performance,
    DROP CHECK ck_session_source,
    DROP INDEX idx_session_performance_start,
    DROP COLUMN performance_id,
    MODIFY COLUMN layout_key VARCHAR(30) NOT NULL;

-- 공연장 배치(키에 '@'가 없다)는 공연 회차만 썼다. 남는 템플릿 좌석에는 모두 등급이 있다.
DELETE FROM hall_seat WHERE layout_key NOT LIKE '%@%';
DELETE FROM hall_layout WHERE layout_key NOT LIKE '%@%';
ALTER TABLE hall_seat MODIFY COLUMN grade VARCHAR(10) NOT NULL;

DROP TABLE sale_performance;
DROP TABLE performance;
DROP TABLE venue;
DROP TABLE hall;
DROP TABLE venue_fetch_failure;
DROP TABLE kopis_call_log;
DROP TABLE kopis_sync_run;
DROP TABLE kopis_sync_lock;
