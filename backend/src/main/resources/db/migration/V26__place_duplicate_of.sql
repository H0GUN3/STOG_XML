-- The SEMAS snapshot lists some shops twice under different store numbers (a shop re-registered keeps its old number too), so
-- search showed the same shop twice. One row per name and road address stays visible; the others point at it and are left out of
-- search and AI recommendations. Rows are kept so trips, posts and imports that already reference them keep working.
-- No foreign key: importers delete place rows in bulk and an unindexed reference would make every delete scan the table.
ALTER TABLE place ADD COLUMN duplicate_of UUID NULL;

WITH ranked AS (
    SELECT p.id,
           first_value(p.id) OVER same AS keep,
           row_number() OVER same AS position
    FROM place p
    WHERE p.source_type = 'SEMAS_STORE' AND p.road_address IS NOT NULL AND p.normalized_name IS NOT NULL
    WINDOW same AS (PARTITION BY p.normalized_name, p.road_address
                    ORDER BY EXISTS (SELECT 1 FROM place_image i WHERE i.place_id = p.id) DESC, p.source_key DESC)
)
UPDATE place p SET duplicate_of = r.keep FROM ranked r WHERE p.id = r.id AND r.position > 1;
