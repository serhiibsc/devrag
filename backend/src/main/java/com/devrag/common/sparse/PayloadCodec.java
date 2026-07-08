package com.devrag.common.sparse;

import io.qdrant.client.ValueFactory;
import io.qdrant.client.grpc.JsonWithInt.Value;
import java.util.HashMap;
import java.util.Map;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;

/**
 * {@code Document.metadata ↔ Qdrant payload} conversion for the raw-client hybrid path, mirroring
 * Spring AI's (package-private) {@code QdrantValueFactory}/{@code QdrantObjectFactory} mapping
 * exactly — same value kinds on write, same Java types on read (notably {@code integerValue →
 * Long}), so a chunk read from a hybrid collection is indistinguishable from one read through
 * {@code QdrantVectorStore}. Byte-parity is locked by {@code PayloadCodecParityTest}; payload
 * fidelity is the single riskiest surface of the hybrid migration (a dropped or re-typed key
 * silently breaks citations, idempotence, or the eval's golden-rank scoring).
 */
@UtilityClass
public class PayloadCodec {

    /** Metadata → payload values. Null values are skipped (Spring AI filters them the same way). */
    public static Map<String, Value> toValueMap(Map<String, ?> metadata) {
        var payload = new HashMap<String, Value>(metadata.size());
        metadata.forEach(
                (key, value) -> {
                    if (value != null) {
                        payload.put(key, value(value));
                    }
                });
        return payload;
    }

    /** Payload → metadata objects (integers come back as {@code Long}, like Spring AI's read). */
    public static Map<String, Object> toObjectMap(Map<String, Value> payload) {
        var map = new HashMap<String, Object>(payload.size());
        payload.forEach(
                (key, value) -> {
                    var object = object(value);
                    if (object != null) {
                        map.put(key, object);
                    }
                });
        return map;
    }

    private static Value value(Object value) {
        return switch (value) {
            case String s -> ValueFactory.value(s);
            case Integer i -> ValueFactory.value((long) i);
            case Long l -> ValueFactory.value((long) l);
            case Float f -> ValueFactory.value((double) f);
            case Double d -> ValueFactory.value((double) d);
            case Boolean b -> ValueFactory.value((boolean) b);
            case java.util.List<?> list ->
                    ValueFactory.list(list.stream().map(PayloadCodec::value).toList());
            case Map<?, ?> map -> {
                var nested = new HashMap<String, Value>(map.size());
                map.forEach((k, v) -> nested.put(String.valueOf(k), value(v)));
                yield ValueFactory.value(nested);
            }
            default ->
                    throw new IllegalArgumentException(
                            "Unsupported metadata value type: " + value.getClass().getName());
        };
    }

    private static @Nullable Object object(Value value) {
        return switch (value.getKindCase()) {
            case STRING_VALUE -> value.getStringValue();
            case INTEGER_VALUE -> value.getIntegerValue();
            case DOUBLE_VALUE -> value.getDoubleValue();
            case BOOL_VALUE -> value.getBoolValue();
            case LIST_VALUE ->
                    value.getListValue().getValuesList().stream()
                            .map(PayloadCodec::object)
                            .toList();
            case STRUCT_VALUE -> toObjectMap(value.getStructValue().getFieldsMap());
            case NULL_VALUE, KIND_NOT_SET -> null;
        };
    }
}
