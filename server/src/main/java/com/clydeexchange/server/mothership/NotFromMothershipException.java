package com.clydeexchange.server.mothership;

/** An order to the crew came without the fleet key. Becomes a 403. */
public class NotFromMothershipException extends RuntimeException {

    public NotFromMothershipException(String message) {
        super(message);
    }
}
