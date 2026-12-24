-- Runs before Hibernate creates the schema in the `h2` dev profile (see application-h2.yml).
-- PostgreSQL compatibility shims, and the tables that have no JPA entity.

-- Entities declare columnDefinition = "jsonb"
CREATE DOMAIN IF NOT EXISTS JSONB AS JSON;

-- No entity: NamedLocks uses plain JDBC
CREATE TABLE IF NOT EXISTS named_locks (
    name         VARCHAR(100) PRIMARY KEY,
    owner        VARCHAR(36)  NOT NULL,
    locked_until BIGINT       NOT NULL
);
