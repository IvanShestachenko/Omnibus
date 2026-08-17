package cz.cvut.ear.bus2holiday.dao.projection;

import java.time.OffsetDateTime;

public interface ReservationTimeoutCandidate {

    Long getId();

    OffsetDateTime getCreatedAt();
}
