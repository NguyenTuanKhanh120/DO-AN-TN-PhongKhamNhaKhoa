WITH legacy_suffix AS (
    SELECT ' Vui lòng liên hệ phòng khám để được hỗ trợ sắp xếp lại lịch khám phù hợp.'::text AS value
)
UPDATE notifications AS notification
SET content = left(notification.content, length(notification.content) - length(suffix.value))
FROM legacy_suffix AS suffix
WHERE right(notification.content, length(suffix.value)) = suffix.value;
