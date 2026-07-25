package cz.cvut.ear.bus2holiday.dao;

import cz.cvut.ear.bus2holiday.model.Admin;

import org.springframework.data.jpa.repository.JpaRepository;

public interface AdminRepository extends JpaRepository<Admin, Long> {}
