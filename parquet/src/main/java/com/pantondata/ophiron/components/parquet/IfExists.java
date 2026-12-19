package com.pantondata.ophiron.components.parquet;

/** What Parquet Output does when its file is there already. */
public enum IfExists {
    /** Keep it; write sales_1.parquet (then _2, _3...). */
    NUMBERED,
    /** Delete it and write a new one. */
    REPLACE,
    /** Stop the job. */
    ERROR
}
