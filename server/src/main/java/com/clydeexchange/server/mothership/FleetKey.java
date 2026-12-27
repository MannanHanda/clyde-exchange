package com.clydeexchange.server.mothership;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * The secret Mothership sends with every order to the crew, in the X-Fleet-Key header. Pausing the bots stops
 * the market for everyone, so it is not something any visitor may do.
 *
 * With no key set, every order is refused. The server can't fall back on "allow this machine only": behind
 * Docker or a reverse proxy, the address a request seems to come from does not prove where it came from.
 */
@Component
public class FleetKey {

    public static final String HEADER = "X-Fleet-Key";

    private final byte[] key;

    public FleetKey(@Value("${exchange.mothership.fleet-key:}") String key) {
        this.key = key.strip().getBytes(StandardCharsets.UTF_8);
    }

    /** @throws NotFromMothershipException unless this is the key */
    public void check(String sent) {
        if (key.length == 0) throw new NotFromMothershipException("Crew controls are off: set FLEET_KEY to turn them on");
        // isEqual takes the same time however much of the key is right, so the time taken gives nothing away
        if (sent == null || !MessageDigest.isEqual(key, sent.getBytes(StandardCharsets.UTF_8))) {
            throw new NotFromMothershipException("Orders to the crew come from Mothership");
        }
    }
}
