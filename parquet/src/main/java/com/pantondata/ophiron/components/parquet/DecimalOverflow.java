package com.pantondata.ophiron.components.parquet;

/** What Parquet Output does with a decimal that has more digits after the point than its column. */
public enum DecimalOverflow {
    /** Stop the job. */
    ERROR,
    /** Round it (half up) to the column's precision. */
    ROUND
}
