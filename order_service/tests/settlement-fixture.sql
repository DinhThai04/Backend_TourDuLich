-- Apply only to the disposable MySQL instance used by M3 tests.
START TRANSACTION;

SET @now = DATE_ADD(UTC_TIMESTAMP(), INTERVAL 7 HOUR);
SET @departure_at = DATE_ADD(@now, INTERVAL 3 DAY);
SET @expires_at = DATE_ADD(@now, INTERVAL 20 MINUTE);

INSERT INTO sgu_catalog.tour_departure
    (tour_id, tour_code, departure_date, return_date, capacity, available_seats, operational_status)
VALUES (1, 'M3-SETTLEMENT-FIXTURE', @departure_at, DATE_ADD(@departure_at, INTERVAL 1 DAY), 12, 11, 'OPEN');
SET @departure_id = LAST_INSERT_ID();

INSERT INTO sgu_order.booking (account_id, created_at, status, tour_departure_id)
VALUES (2, @now, 'PENDING_PAYMENT', @departure_id);
SET @booking_id = LAST_INSERT_ID();

INSERT INTO sgu_order.customer (booking_id, full_name, birthdate, gender, booking_type, status)
VALUES (@booking_id, 'M3 test passenger', '1990-01-10', 1, 'ADULT', 'BOOKED');

INSERT INTO sgu_order.booking_reservation
    (booking_id, departure_id, departure_at, seats, status, expires_at, created_at, updated_at)
VALUES (@booking_id, @departure_id, @departure_at, 1, 'CHECKOUT', @expires_at, @now, @now);

INSERT INTO sgu_catalog.departure_hold
    (hold_id, departure_id, booking_id, seats, status, expires_at, created_at)
VALUES (UUID(), @departure_id, @booking_id, 1, 'CHECKOUT', @expires_at, @now);

SET @txn_ref = REPLACE(UUID(), '-', '');
INSERT INTO sgu_order.vnpay_transaction (txn_ref, account_id, amount_vnd, booking_id, created_at, expires_at, status)
VALUES (@txn_ref, 2, 200000, @booking_id, @now, @expires_at, 'PENDING');
COMMIT;

SELECT @booking_id, @txn_ref, DATE_FORMAT(@now, '%Y%m%d%H%i%s'),
       DATE_FORMAT(DATE_ADD(@expires_at, INTERVAL 1 MINUTE), '%Y%m%d%H%i%s');
