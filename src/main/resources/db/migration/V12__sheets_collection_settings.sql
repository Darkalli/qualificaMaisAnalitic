CREATE TABLE sheets_collection_settings (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    enabled BOOLEAN,
    spreadsheet_id VARCHAR(255)
);

INSERT INTO sheets_collection_settings (id) VALUES (1);
