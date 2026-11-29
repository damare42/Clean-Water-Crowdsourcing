-- Version 2: water source reports and water purity reports.
--
-- Report numbers are the stable ids. As on the desktop they start at 1 per kind and each new
-- report gets the highest number + 1, assigned under a transaction lock, so numbers have no
-- gaps and become visible in order (keyset paging by number never skips a report).
-- reporter_id links to the account (kept when the account is deleted: deletes are soft);
-- reporter_name is the username when the report was filed. reported_at is the server's clock.
-- The CHECKs mirror the core's validation (model.Validation and the enums).

create table source_reports (
    number          integer          primary key check (number > 0),
    reporter_id     uuid             references accounts (id),
    reporter_name   text             not null check (length(reporter_name) between 1 and 200),
    reported_at     timestamptz      not null,
    latitude        double precision not null check (latitude between -90 and 90),
    longitude       double precision not null check (longitude between -180 and 180),
    water_type      text             not null check (water_type in ('Lake', 'River', 'Creek', 'Well', 'Stream',
                                                                     'Pond', 'Oasis', 'Spout')),
    water_condition text             not null check (water_condition in ('Clear', 'Muddy', 'Potable', 'Waste'))
);
-- Bounding-box queries (maps).
create index source_reports_location on source_reports (latitude, longitude);
create index source_reports_reported_at on source_reports (reported_at);
create index source_reports_reporter on source_reports (reporter_id);

create table purity_reports (
    number            integer          primary key check (number > 0),
    reporter_id       uuid             references accounts (id),
    reporter_name     text             not null check (length(reporter_name) between 1 and 200),
    reported_at       timestamptz      not null,
    latitude          double precision not null check (latitude between -90 and 90),
    longitude         double precision not null check (longitude between -180 and 180),
    overall_condition text             not null check (overall_condition in ('Safe', 'Treatable', 'Unsafe')),
    virus_ppm         double precision not null check (virus_ppm between 0 and 1000000),
    contaminant_ppm   double precision not null check (contaminant_ppm between 0 and 1000000)
);
create index purity_reports_location on purity_reports (latitude, longitude);
-- The purity history: a year's reports, then the bounding box around the location.
create index purity_reports_time_location on purity_reports (reported_at, latitude, longitude);
create index purity_reports_reporter on purity_reports (reporter_id);
