// SQL predicates shared by every route that mutates club state. Arguments are listed per predicate.
export const roles = ["member", "host", "admin"];

// (club, user)
export const activeMember = "EXISTS (SELECT 1 FROM memberships WHERE club_id = ? AND account_id = ? AND state = 'active')";

// (user)
export const enabledAdmin = "EXISTS (SELECT 1 FROM accounts WHERE id = ? AND role = 'admin' AND disabled_at IS NULL)";

// (club, user, user): the enabled host who owns the club, or any enabled administrator.
export const manages = `(EXISTS (SELECT 1 FROM clubs JOIN accounts ON accounts.id = clubs.owner_id
  WHERE clubs.id = ? AND clubs.owner_id = ? AND accounts.disabled_at IS NULL AND accounts.role IN ('host', 'admin')) OR ${enabledAdmin})`;

// (club, user, user): members see a club; administrators see every club without joining.
export const clubAccess = `(${activeMember} OR ${enabledAdmin})`;

// (account, catalog): a host granted that library by an administrator, or any enabled administrator.
export const catalogGranted = `(EXISTS (SELECT 1 FROM catalog_grants JOIN accounts ON accounts.id = catalog_grants.account_id
  WHERE catalog_grants.account_id = ? AND catalog_grants.catalog_id = ? AND accounts.disabled_at IS NULL AND accounts.role = 'host') OR ${enabledAdmin})`;

// (account): an enabled account allowed to own clubs.
export const canOwnClubs = "EXISTS (SELECT 1 FROM accounts WHERE id = ? AND disabled_at IS NULL AND role IN ('host', 'admin'))";
