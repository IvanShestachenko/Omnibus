package cz.cvut.ear.bus2holiday.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cz.cvut.ear.bus2holiday.TestContainerConfig;
import cz.cvut.ear.bus2holiday.model.*;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

@SpringBootTest
@Transactional
public class NamedQueriesTest extends TestContainerConfig {

    @PersistenceContext private EntityManager em;

    @Autowired private UserRepository userRepository;
    @Autowired private RouteRepository routeRepository;
    @Autowired private TerminalRepository terminalRepository;
    @Autowired private TripRepository tripRepository;
    @Autowired private BusRepository busRepository;
    @Autowired private DriverRepository driverRepository;

    @Test
    public void findAllActive_ShouldReturnOnlyActiveRoutes() {
        Route activeRoute = new Route();
        activeRoute.setName("Active Route");
        activeRoute.setActive(true);
        routeRepository.save(activeRoute);

        Route inactiveRoute = new Route();
        inactiveRoute.setName("Inactive Route");
        inactiveRoute.setActive(false);
        routeRepository.save(inactiveRoute);

        List<Route> result =
                em.createNamedQuery("Route.findAllActive", Route.class).getResultList();

        assertEquals(1, result.size());
        assertEquals("Active Route", result.get(0).getName());
    }

    @Test
    public void findAllTerminals_ShouldReturnAllTerminals() {
        Terminal t1 = new Terminal();
        t1.setName("Terminal 1");
        t1.setCity("Prague");
        t1.setCountry("Czech Republic");
        t1.setStreet("Main St");
        t1.setBuildingNumber("1");
        t1.setPostcode("11000");
        t1.setLatitude(BigDecimal.valueOf(50.0));
        t1.setLongitude(BigDecimal.valueOf(14.0));
        terminalRepository.save(t1);

        Terminal t2 = new Terminal();
        t2.setName("Terminal 2");
        t2.setCity("Brno");
        t2.setCountry("Czech Republic");
        t2.setStreet("Second St");
        t2.setBuildingNumber("2");
        t2.setPostcode("60200");
        t2.setLatitude(BigDecimal.valueOf(49.0));
        t2.setLongitude(BigDecimal.valueOf(16.0));
        terminalRepository.save(t2);

        List<Terminal> result =
                em.createNamedQuery("Terminal.findAllTerminals", Terminal.class).getResultList();

        assertTrue(result.size() >= 2);
    }

    @Test
    public void findTripByRoute_ShouldReturnTripsForRoute() {
        Route route1 = new Route();
        route1.setName("Route 1");
        routeRepository.save(route1);

        Route route2 = new Route();
        route2.setName("Route 2");
        routeRepository.save(route2);

        Bus bus = new Bus();
        bus.setRegistrationNumber("1A2-3456");
        bus.setModel("Mercedes");
        bus.setManufacturer("Daimler");
        bus.setYear((short) 2020);
        bus.setTotalSeats(50);
        bus.setSeatLayout("{}");
        busRepository.save(bus);

        Driver driver = new Driver();
        driver.setEmail("driver.queries@test.com");
        driver.setPasswordHash("hash");
        driver.setFirstName("Driver");
        driver.setLastName("Queries");
        driver.setLicenseNumber("DL-queries");
        driver.setLicenseExpiry(LocalDate.now().plusYears(5));
        driver.setAvailable(true);
        Driver savedDriver = driverRepository.save(driver);

        Trip trip1 = new Trip();
        trip1.setRoute(route1);
        trip1.setBus(bus);
        trip1.setDriver(savedDriver);
        trip1.setPriceKoefficient(BigDecimal.ONE);
        trip1.setDepartureDatetime(OffsetDateTime.now(ZoneOffset.UTC).plusDays(1));
        trip1.setArrivalDatetime(OffsetDateTime.now(ZoneOffset.UTC).plusDays(1).plusHours(2));
        tripRepository.save(trip1);

        Trip trip2 = new Trip();
        trip2.setRoute(route2);
        trip2.setBus(bus);
        trip2.setDriver(savedDriver);
        trip2.setPriceKoefficient(BigDecimal.ONE);
        trip2.setDepartureDatetime(OffsetDateTime.now(ZoneOffset.UTC).plusDays(2));
        trip2.setArrivalDatetime(OffsetDateTime.now(ZoneOffset.UTC).plusDays(2).plusHours(2));
        tripRepository.save(trip2);

        List<Trip> result =
                em.createNamedQuery("Trip.findTripByRoute", Trip.class)
                        .setParameter("route", route1)
                        .getResultList();

        assertEquals(1, result.size());
        assertEquals(trip1.getId(), result.get(0).getId());
    }

    @Test
    public void findBannedUserIdsSince_ShouldResolveAcrossConcreteSubtypes() {
        // User is now an abstract JOINED-inheritance root — this locks down that JPQL against it
        // (banned/bannedAt live on the abstract class) still resolves correctly no matter which
        // concrete leaf table (passenger vs driver) the row actually lives in.
        Passenger bannedPassenger = new Passenger();
        bannedPassenger.setEmail("banned.passenger@test.com");
        bannedPassenger.setPasswordHash("hash");
        bannedPassenger.setFirstName("Banned");
        bannedPassenger.setLastName("Passenger");
        bannedPassenger.ban();
        userRepository.save(bannedPassenger);

        Driver bannedDriver = new Driver();
        bannedDriver.setEmail("banned.driver@test.com");
        bannedDriver.setPasswordHash("hash");
        bannedDriver.setFirstName("Banned");
        bannedDriver.setLastName("Driver");
        bannedDriver.setLicenseNumber("DL-banned");
        bannedDriver.setLicenseExpiry(LocalDate.now().plusYears(1));
        bannedDriver.ban();
        driverRepository.save(bannedDriver);

        Passenger notBanned = new Passenger();
        notBanned.setEmail("not.banned@test.com");
        notBanned.setPasswordHash("hash");
        notBanned.setFirstName("Not");
        notBanned.setLastName("Banned");
        userRepository.save(notBanned);

        List<Long> bannedIds =
                userRepository.findBannedUserIdsSince(OffsetDateTime.now(ZoneOffset.UTC).minusDays(2));

        assertTrue(bannedIds.contains(bannedPassenger.getId()));
        assertTrue(bannedIds.contains(bannedDriver.getId()));
        assertTrue(!bannedIds.contains(notBanned.getId()));
    }
}
