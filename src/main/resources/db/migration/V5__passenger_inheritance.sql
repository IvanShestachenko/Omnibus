-- Introduces the Passenger role and moves User/Driver/Admin/SuperAdmin from a
-- @OneToOne composition mapping to real JPA JOINED-table inheritance. The
-- driver/admin/super_admin tables already have the exact PK/FK shape JOINED
-- inheritance expects (user_id as PK, FK'd to their parent table).
--
-- created_at is now declared once, on the abstract User root, and inherited by
-- every subclass rather than re-declared per leaf table. driver/admin/super_admin
-- each carried their own created_at column under the old composition mapping;
-- those are now unmapped by any entity field, so they're dropped here in favor
-- of the single "user".created_at that JOINED inheritance already gives every row.

CREATE TABLE IF NOT EXISTS passenger (
    "user_id" BIGINT PRIMARY KEY REFERENCES "user"("id") ON DELETE CASCADE ON UPDATE CASCADE
);

ALTER TABLE driver DROP COLUMN IF EXISTS "created_at";
ALTER TABLE admin DROP COLUMN IF EXISTS "created_at";
ALTER TABLE super_admin DROP COLUMN IF EXISTS "created_at";

-- Every existing user with no driver/admin row becomes a Passenger. Required so
-- polymorphic loads of the (now abstract) User never hit a "user" row with no
-- matching leaf-table row, which Hibernate cannot resolve to a concrete type.
INSERT INTO passenger ("user_id")
SELECT "id" FROM "user" u WHERE
    NOT EXISTS (SELECT 1 FROM driver d WHERE d.user_id = u.id) AND
    NOT EXISTS (SELECT 1 FROM admin a WHERE a.user_id = u.id)
ON CONFLICT ("user_id") DO NOTHING;
