package com.pantondata.ophiron.components.parquet;

/** What Parquet Input does with a nested column (a list, a map or a structure). */
public enum NestedColumns {
    /** Stop the job. */
    ERROR,
    /** Read it as JSON text, into a String column. */
    JSON
}
