-- PLACE-DETAIL-001: TourAPI detail text (description, hours, closed days, fee, contact) for a TourAPI place, fetched the first
-- time its detail screen is opened (the free account allows about 1,000 calls a day, too few to load all places at once).
-- fetched_at decides when it is fetched again; a row with every column NULL means TourAPI had nothing to add.
CREATE TABLE place_tour_detail (
    place_id UUID PRIMARY KEY REFERENCES place(id) ON DELETE CASCADE,
    overview VARCHAR(6000) NULL,
    hours VARCHAR(500) NULL,
    closed VARCHAR(500) NULL,
    fee VARCHAR(1000) NULL,
    contact VARCHAR(300) NULL,
    homepage VARCHAR(500) NULL,
    period VARCHAR(40) NULL,
    fetched_at TIMESTAMPTZ NOT NULL
);
