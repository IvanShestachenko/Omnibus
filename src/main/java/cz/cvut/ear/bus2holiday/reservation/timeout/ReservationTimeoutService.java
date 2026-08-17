package cz.cvut.ear.bus2holiday.reservation.timeout;

import cz.cvut.ear.bus2holiday.dao.ReservationRepository;
import cz.cvut.ear.bus2holiday.model.Reservation;
import cz.cvut.ear.bus2holiday.model.enums.ReservationStatus;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationTimeoutService {

    private final ReservationRepository reservationRepository;

    public ReservationTimeoutService(ReservationRepository reservationRepository) {
        this.reservationRepository = reservationRepository;
    }

    @Transactional
    public Result expireIfPending(Long reservationId) {
        Reservation reservation =
                reservationRepository.findByIdForUpdate(reservationId).orElse(null);
        if (reservation == null) {
            return Result.MISSING;
        }
        if (reservation.getStatus() != ReservationStatus.PENDING) {
            return Result.ALREADY_RESOLVED;
        }

        reservation.setStatus(ReservationStatus.TIMED_OUT);
        return Result.TIMED_OUT;
    }

    public enum Result {
        TIMED_OUT,
        ALREADY_RESOLVED,
        MISSING
    }
}
