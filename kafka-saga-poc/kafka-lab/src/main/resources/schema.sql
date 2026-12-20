-- What the producer claims to have sent (only for sends we consider "happened").
CREATE TABLE IF NOT EXISTS lab_produced (
    message_id  VARCHAR PRIMARY KEY,
    producer    VARCHAR NOT NULL,
    created_at  TIMESTAMP DEFAULT now()
);

-- The "side effect" of processing a message (think: "email sent", "row inserted").
-- One row per processing. Two rows for the same (consumer, message_id) = a DUPLICATE.
CREATE TABLE IF NOT EXISTS lab_side_effects (
    id          BIGSERIAL PRIMARY KEY,
    consumer    VARCHAR NOT NULL,
    message_id  VARCHAR NOT NULL,
    created_at  TIMESTAMP DEFAULT now()
);

-- De-dup table used by the idempotent consumer.
CREATE TABLE IF NOT EXISTS lab_processed (
    consumer    VARCHAR NOT NULL,
    message_id  VARCHAR NOT NULL,
    PRIMARY KEY (consumer, message_id)
);
