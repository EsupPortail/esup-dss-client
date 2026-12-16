package org.esupportail.esupdssclient.dssclient;

import org.esupportail.esupdssclient.api.*;
import org.esupportail.esupdssclient.i18n.I18n;
import com.google.gson.Gson;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** A fresh, non-interactive inventory. Configuration fingerprints never leave the process. */
final class LocalSigningModes {
    private final EsupDSSClientAPI api;
    private final DssClientAssociation association;
    private final Gson gson = new Gson();
    LocalSigningModes(EsupDSSClientAPI api, DssClientAssociation association) {
        this.api = api;
        this.association = association;
    }
    String id(Product product) {
        String identity = product.getClass().getName();
        if (product instanceof ConfiguredKeystore) {
            ConfiguredKeystore configuredKeystore = (ConfiguredKeystore) product;
            identity += "|" + configuredKeystore.getType() + "|" + configuredKeystore.getUrl();
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(association.getSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((association.getDeviceId() + "|" + identity).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) { throw new IllegalStateException("Mode identity unavailable", exception); }
    }
    List<Product> products() { return api.detectProducts(); }
    Product resolve(String modeId) {
        for (Product product : products()) {
            if (!(product instanceof NewKeystore) && id(product).equals(modeId)) { return product; }
        }
        return null;
    }
    Map<String, Object> inventory(String correlationId) {
        List<Map<String, Object>> modes = new ArrayList<>();
        boolean canAdd = false;
        int keystoreIndex = 0;
        for (Product product : products()) {
            if (product instanceof NewKeystore) { canAdd = true; continue; }
            String kind = product.getClass().getSimpleName().toUpperCase(Locale.ROOT);
            String displayName = product.getLabel();
            String availability = "REQUIRES_INTERACTION";
            if (product instanceof ConfiguredKeystore) {
                ConfiguredKeystore configuredKeystore = (ConfiguredKeystore) product;
                kind = configuredKeystore.getType().name();
                displayName = I18n.text("signing.local.keystore", ++keystoreIndex);
                availability = "AVAILABLE";
            }
            if (!product.isEnabled()) { availability = "UNAVAILABLE"; }
            modes.add(Map.of("modeId", id(product), "kind", kind, "displayName", displayName, "availability", availability));
        }
        return Map.of("type", "local_modes_response", "correlationId", correlationId,
                "inventoryId", inventoryId(modes), "canAddPkcs12", canAdd, "modes", modes);
    }
    private String inventoryId(List<Map<String, Object>> modes) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(gson.toJson(modes).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) { throw new IllegalStateException(exception); }
    }
}
