package cz.cvut.ear.bus2holiday.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public record CreateReservationRequest(
        @NotNull @Positive Long tripId,
        @NotNull @Positive Integer fromStopOrder,
        @NotNull @Positive Integer toStopOrder,
        @Valid @NotEmpty @Size(max = 10) List<PassengerSeatRequest> passengers
) {}
