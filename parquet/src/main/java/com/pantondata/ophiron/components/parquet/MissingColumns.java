package com.pantondata.ophiron.components.parquet;

/** What Parquet Input does with a schema column the file does not have. */
public enum MissingColumns {
    /** Stop the job. */
    ERROR,
    /** Give it an empty value. */
    EMPTY
}
