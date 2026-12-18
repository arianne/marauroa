/***************************************************************************
 *                   (C) Copyright 2026 - Marauroa                         *
 ***************************************************************************/
package marauroa.tools.h2;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

import marauroa.common.game.RPObject;
import marauroa.server.db.H2FileFixtureTransaction;
import marauroa.server.game.db.RPObjectDAO;
import marauroa.server.game.rp.RPObjectFactory;

/** Test-only child JVM which advances identity state through real DAO operations. */
public final class H2IdentitySourceFixture {
    private H2IdentitySourceFixture() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected one isolated H2 1.4.198 fixture copy");
        }
        Path database = Paths.get(args[0]);
        Properties output = new Properties();
        try (H2FileFixtureTransaction transaction = H2FileFixtureTransaction.open(database)) {
            RPObjectDAO objects = new FixtureRPObjectDAO();
            RPObject rolledBack = new RPObject();
            rolledBack.put("fixture", "rolled-back-allocation");
            int allocated = objects.storeRPObject(transaction, rolledBack);
            transaction.rollbackWork();

            // Deleting the highest retained ID proves next allocation is not MAX(id)+1.
            objects.removeRPObject(transaction, 2);
            transaction.commitWork();
            output.setProperty("source.rolledback.id", Integer.toString(allocated));
            output.setProperty("source.next.object.id", Integer.toString(allocated + 1));
            output.setProperty("source.deleted.object.id", "2");
        }
        output.store(System.out, "H2 identity source fixture");
    }

    private static final class FixtureRPObjectDAO extends RPObjectDAO {
        private FixtureRPObjectDAO() throws Exception {
            super(RPObjectFactory.get());
        }
    }
}
