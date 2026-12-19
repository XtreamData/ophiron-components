package com.pantondata.ophiron.components.parquet;

import java.io.IOException;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.talend.sdk.component.api.record.Record;
import org.talend.sdk.component.api.record.Schema;
import org.talend.sdk.component.runtime.record.RecordBuilderFactoryImpl;

/** Test helpers: writing rows through Parquet Output's outputs, reading them back through Parquet Input itself. */
final class Rows {

    private Rows() {}

    /** Writes rows as Parquet Output does; returns NB_FILE. */
    static int write(OutputConfiguration cfg, List<Object[]> rows) throws IOException {
        try (Store store = Store.of(cfg.getStorage())) {
            Outputs out = Outputs.of(cfg, store);
            for (Object[] r : rows) out.write(r);
            out.close();
            return out.files();
        }
    }

    /** What Parquet Input reads: each row's values in the schema's order (dates as Date), and NB_FILE. */
    record Read(List<Object[]> rows, int files) {}

    static Read read(InputConfiguration cfg) throws IOException {
        ParquetInput in = new ParquetInput(cfg, new RecordBuilderFactoryImpl("test"));
        List<Object[]> out = new ArrayList<>();
        in.open();
        try {
            for (Record r = in.next(); r != null; r = in.next()) {
                List<Schema.Entry> es = r.getSchema().getEntries();
                Object[] v = new Object[es.size()];
                for (int i = 0; i < es.size(); i++) {
                    Object o = r.get(Object.class, es.get(i).getName());
                    v[i] = o instanceof ZonedDateTime z ? Date.from(z.toInstant())
                            : es.get(i).getType() == Schema.Type.DATETIME && o instanceof Long ms ? new Date(ms) : o;
                }
                out.add(v);
            }
            Map<String, Object> vars = in.afterVariables();
            return new Read(out, (Integer) vars.get("NB_FILE"));
        } finally {
            in.close();
        }
    }

    static Column col(String name, String type) {
        return new Column(name, "id_" + type);
    }
}
