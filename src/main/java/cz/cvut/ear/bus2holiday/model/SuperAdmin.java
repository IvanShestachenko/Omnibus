package cz.cvut.ear.bus2holiday.model;

import jakarta.persistence.Entity;
import jakarta.persistence.PrimaryKeyJoinColumn;
import jakarta.persistence.Table;

@Entity
@Table(name = "super_admin")
@PrimaryKeyJoinColumn(name = "user_id")
public class SuperAdmin extends Admin {

    @Override
    public String getRoleName() {
        return "super_admin";
    }
}
