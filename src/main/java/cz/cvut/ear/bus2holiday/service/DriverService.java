package cz.cvut.ear.bus2holiday.service;

import cz.cvut.ear.bus2holiday.dao.DriverRepository;
import cz.cvut.ear.bus2holiday.dao.TripRepository;
import cz.cvut.ear.bus2holiday.dao.UserRepository;
import cz.cvut.ear.bus2holiday.model.Driver;
import cz.cvut.ear.bus2holiday.model.Passenger;
import cz.cvut.ear.bus2holiday.model.Trip;
import cz.cvut.ear.bus2holiday.model.User;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.PersistenceContext;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class DriverService {

    private final DriverRepository driverRepository;
    private final UserRepository userRepository;
    private final TripRepository tripRepository;

    @PersistenceContext private EntityManager entityManager;

    public DriverService(
            DriverRepository driverRepository,
            UserRepository userRepository,
            TripRepository tripRepository) {
        this.driverRepository = driverRepository;
        this.userRepository = userRepository;
        this.tripRepository = tripRepository;
    }

    @Transactional(readOnly = true)
    public List<Driver> findAll() {
        return driverRepository.findAll();
    }

    @Transactional(readOnly = true)
    public Driver findById(Long id) {
        return driverRepository
                .findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Driver not found with id: " + id));
    }

    /**
     * Creates a brand-new driver account (no id in the request body), or promotes an existing
     * passenger to driver (id present). JOINED inheritance handles the brand-new case for free
     * (Hibernate inserts into {@code user} then {@code driver} in one {@code save}), but promoting
     * an existing row requires moving it out of the {@code passenger} leaf table by hand — JPA has
     * no supported way to change an entity's mapped subtype in place, and the id is IDENTITY-generated
     * so it can't be re-persisted through the normal entity APIs.
     */
    @Transactional
    public Driver create(Driver driverData) {
        Long userId = driverData.getId();
        if (userId == null) {
            return driverRepository.save(driverData);
        }
        return promoteToDriver(userId, driverData);
    }

    private Driver promoteToDriver(Long userId, Driver driverData) {
        User existing =
                userRepository
                        .findById(userId)
                        .orElseThrow(
                                () -> new EntityNotFoundException("User not found with id: " + userId));
        if (!(existing instanceof Passenger)) {
            throw new IllegalStateException(
                    "Cannot promote user " + userId + " to driver: already a " + existing.getRoleName());
        }

        entityManager
                .createNativeQuery("DELETE FROM passenger WHERE user_id = ?1")
                .setParameter(1, userId)
                .executeUpdate();
        entityManager
                .createNativeQuery(
                        "INSERT INTO driver(user_id, license_number, license_expiry, is_available) "
                                + "VALUES (?1, ?2, ?3, true)")
                .setParameter(1, userId)
                .setParameter(2, driverData.getLicenseNumber())
                .setParameter(3, driverData.getLicenseExpiry())
                .executeUpdate();

        // Drop the stale Passenger held in the persistence context so the next load resolves to Driver.
        entityManager.clear();
        return findById(userId);
    }

    @Transactional
    public Driver update(Long id, Driver driverData) {
        Driver existing = findById(id);
        existing.setLicenseNumber(driverData.getLicenseNumber());
        existing.setLicenseExpiry(driverData.getLicenseExpiry());
        existing.setAvailable(driverData.isAvailable());
        return driverRepository.save(existing);
    }

    @Transactional
    public void updateAvailability(Long id, boolean isAvailable) {
        Driver driver = findById(id);
        driver.setAvailable(isAvailable);
        driverRepository.save(driver);
    }

    @Transactional(readOnly = true)
    public List<Trip> getTrips(Long driverId) {
        return tripRepository.findByDriverId(driverId);
    }
}
