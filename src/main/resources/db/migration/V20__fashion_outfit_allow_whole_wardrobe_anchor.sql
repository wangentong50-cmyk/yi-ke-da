-- A whole-wardrobe recommendation has no single anchor item. Keep the column for
-- anchored recommendations, but allow NULL for the server-side whole-wardrobe path.
ALTER TABLE fashion_outfit_recommendation_runs
    MODIFY COLUMN anchor_wardrobe_item_id BIGINT NULL;
