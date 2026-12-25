CREATE TABLE IF NOT EXISTS rag_document (
    doc_id       VARCHAR(64) PRIMARY KEY,
    filename     VARCHAR(255) NOT NULL,
    description  VARCHAR(500),
    sha256       VARCHAR(64) NOT NULL UNIQUE,
    chunk_count  INT NOT NULL,
    created_at   TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
