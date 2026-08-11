package cz.cvut.ear.bus2holiday.model;

import jakarta.persistence.Entity;
import jakarta.persistence.PrimaryKeyJoinColumn;
import jakarta.persistence.Table;

/** A registered customer — the default role for anyone who signs up via {@code /api/auth/register}. */
@Entity
@Table(name = "passenger")
@PrimaryKeyJoinColumn(name = "user_id")
public class Passenger extends User {

    @Override
    public String getRoleName() {
        return "passenger";
    }
}
