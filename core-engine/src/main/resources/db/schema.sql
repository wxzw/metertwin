-- MeterTwin SQLite schema (WAL mode enabled by SqliteDatabaseInitializer)

CREATE TABLE IF NOT EXISTS channels (
    id              TEXT PRIMARY KEY,
    name            TEXT NOT NULL,
    mode            TEXT NOT NULL,
    host            TEXT NOT NULL,
    port            INTEGER NOT NULL,
    protocol_family TEXT NOT NULL,
    config_json     TEXT NOT NULL,
    updated_at      INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS meters (
    id           TEXT PRIMARY KEY,
    logical_addr TEXT NOT NULL UNIQUE,
    name         TEXT,
    channel_id   TEXT NOT NULL REFERENCES channels(id),
    template_id  TEXT NOT NULL,
    auto_online  INTEGER NOT NULL DEFAULT 0,
    profile_json TEXT NOT NULL,
    created_at   INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS dcus (
    id           TEXT PRIMARY KEY,
    logical_addr TEXT NOT NULL UNIQUE,
    name         TEXT,
    channel_id   TEXT NOT NULL REFERENCES channels(id),
    gateway_mode TEXT NOT NULL,
    profile_json TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS dcu_children (
    dcu_id       TEXT NOT NULL REFERENCES dcus(id) ON DELETE CASCADE,
    meter_addr   TEXT NOT NULL UNIQUE,
    route_key    TEXT NOT NULL,
    model_name   TEXT,
    profile_json TEXT NOT NULL,
    PRIMARY KEY (dcu_id, meter_addr)
);

CREATE TABLE IF NOT EXISTS meter_twin_states (
    meter_addr         TEXT PRIMARY KEY,
    persona            TEXT NOT NULL,
    condition          TEXT NOT NULL,
    base_energy_kwh    REAL NOT NULL DEFAULT 0.0,
    invocation_counter INTEGER NOT NULL DEFAULT 1,
    relay_closed       INTEGER NOT NULL DEFAULT 1,
    time_offset_sec    INTEGER NOT NULL DEFAULT 0,
    state_ext_json     TEXT NOT NULL,
    updated_at         INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS custom_catalog_items (
    id         TEXT PRIMARY KEY,
    protocol   TEXT NOT NULL,
    code       TEXT NOT NULL,
    item_json  TEXT NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS packet_logs (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    ts_ms      INTEGER NOT NULL,
    meter_addr TEXT,
    direction  TEXT NOT NULL,
    level      TEXT NOT NULL,
    summary    TEXT NOT NULL,
    obis_tags  TEXT,
    raw_hex    TEXT
);

CREATE INDEX IF NOT EXISTS idx_logs_ts ON packet_logs(ts_ms DESC);
CREATE INDEX IF NOT EXISTS idx_logs_addr_ts ON packet_logs(meter_addr, ts_ms DESC);
CREATE INDEX IF NOT EXISTS idx_meters_channel ON meters(channel_id);

-- Virtual STS Token HSM configuration, KMF supply keys, and audit logs
CREATE TABLE IF NOT EXISTS hsm_config (
    id                TEXT PRIMARY KEY,
    tcp_enabled       INTEGER NOT NULL DEFAULT 1,
    tcp_host          TEXT NOT NULL DEFAULT '0.0.0.0',
    tcp_port          INTEGER NOT NULL DEFAULT 9060,
    framing_mode      TEXT NOT NULL DEFAULT 'AUTO',
    default_iin       TEXT NOT NULL DEFAULT '600727',
    default_base_year INTEGER NOT NULL DEFAULT 2014,
    ddtk_hex          TEXT NOT NULL DEFAULT '5A5A5A5A5A5A5A5A',
    fault_mode        TEXT NOT NULL DEFAULT 'NORMAL',
    updated_at        INTEGER NOT NULL
);

CREATE TABLE IF NOT EXISTS hsm_supply_keys (
    id              TEXT PRIMARY KEY,
    sgc             TEXT NOT NULL,
    krn             INTEGER NOT NULL,
    ea_code         INTEGER NOT NULL DEFAULT 7,
    vending_key_hex TEXT NOT NULL,
    base_date_year  INTEGER NOT NULL DEFAULT 2014,
    status          TEXT NOT NULL DEFAULT 'ACTIVE',
    remark          TEXT,
    updated_at      INTEGER NOT NULL,
    UNIQUE (sgc, krn)
);

CREATE TABLE IF NOT EXISTS hsm_audit_logs (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    ts_ms           INTEGER NOT NULL,
    source          TEXT NOT NULL,
    remote_addr     TEXT,
    cmd_type        TEXT NOT NULL,
    drn             TEXT,
    req_summary     TEXT NOT NULL,
    raw_request     TEXT,
    result_code     TEXT NOT NULL,
    tokens_out      TEXT,
    latency_ms      INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_hsm_audit_ts ON hsm_audit_logs(ts_ms DESC);
CREATE INDEX IF NOT EXISTS idx_hsm_audit_drn ON hsm_audit_logs(drn, ts_ms DESC);
