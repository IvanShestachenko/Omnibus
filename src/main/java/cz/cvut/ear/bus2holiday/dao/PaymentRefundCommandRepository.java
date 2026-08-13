package cz.cvut.ear.bus2holiday.dao;

import cz.cvut.ear.bus2holiday.model.PaymentRefundCommand;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface PaymentRefundCommandRepository
        extends JpaRepository<PaymentRefundCommand, UUID> {}
