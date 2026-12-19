package com.pantondata.ophiron.components.parquet;

/** How Parquet on Azure Data Lake Storage signs in. */
public enum AdlsSignIn {
    ACCOUNT_KEY, SAS_TOKEN, SERVICE_PRINCIPAL, DEFAULT
}
