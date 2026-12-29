package com.quinsoft.zeidon.test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import com.quinsoft.zeidon.EntityCursor;
import com.quinsoft.zeidon.EntityInstance;
import com.quinsoft.zeidon.ObjectEngine;
import com.quinsoft.zeidon.Task;
import com.quinsoft.zeidon.View;
import com.quinsoft.zeidon.standardoe.JavaObjectEngine;
import com.quinsoft.zeidon.utils.QualificationBuilder;

/**
 * Commit tests against Northwind.  Northwind LODs have no genkey handler, so they are
 * committed by CommitToSqlWithDbGeneratedKeys (ZENCAs tests use CommitToDbUsingGenkeyHandler).
 */
public class TestNorthwindCommit
{
    private static final int    EMPLOYEE_ID  = 1;
    private static final String TERRITORY_ID = "01581";

    private ObjectEngine oe;
    private Task         northwind;

    @Before
    public void setUp() throws Exception
    {
        oe = JavaObjectEngine.getInstance();
        northwind = oe.createTask( "Northwind" );
        removeTestRow();
    }

    @After
    public void tearDown() throws Exception
    {
        removeTestRow();
        northwind.dropTask();
    }

    private View activateEmployee()
    {
        return new QualificationBuilder( northwind ).setLodDef( "Employee" )
                                                    .addAttribQual( "EmployeeId", EMPLOYEE_ID )
                                                    .activate();
    }

    /**
     * Number of Territory entities under the employee with TERRITORY_ID.
     */
    private int countTerritory( View employee )
    {
        int count = 0;
        for ( EntityInstance t : employee.cursor( "Territory" ).eachEntity() )
        {
            if ( TERRITORY_ID.equals( t.getAttribute( "TerritoryId" ).getString() ) )
                count++;
        }

        return count;
    }

    /**
     * Remove the test row so each run starts clean.  This uses JDBC instead of excluding the
     * Territory because that exclude currently fails in CommitToSqlWithDbGeneratedKeys: it
     * nulls Territory.REGIONID (the FK to the Region child) and REGIONID is required.
     */
    private void removeTestRow() throws Exception
    {
        String db = getClass().getClassLoader().getResource( "testdata/northwind/data/northwind.sqlite" ).getPath();
        try ( Connection conn = DriverManager.getConnection( "jdbc:sqlite:" + db );
              PreparedStatement stmt = conn.prepareStatement( "DELETE FROM employeeterritories WHERE EmployeeID = ? AND TerritoryID = ?" ) )
        {
            stmt.setInt( 1, EMPLOYEE_ID );
            stmt.setString( 2, TERRITORY_ID );
            stmt.executeUpdate();
        }
    }

    /**
     * Two OIs hold the same employee, with the Employee roots linked (as after
     * RelinkInstanceToInstance), and both include the same territory (many-to-many, so a row
     * in EmployeeTerritories).  They are committed separately.  The first commit writes the row
     * and must mark the other OI's include as a duplicate (markDuplicateRelationships);
     * otherwise the second commit inserts the same row again and fails on the primary key.
     */
    @Test
    public void testIncludeSameManyToManyInTwoViews()
    {
        View region = new QualificationBuilder( northwind ).setLodDef( "Region" )
                                                           .addAttribQual( "Territory", "TerritoryId", "=", TERRITORY_ID )
                                                           .activate();
        EntityCursor source = region.cursor( "Territory" );
        Assert.assertTrue( "Test territory " + TERRITORY_ID + " not found",
                           source.setFirst( "TerritoryId", TERRITORY_ID, "Region" ).isSet() );

        View emp1 = activateEmployee();
        View emp2 = activateEmployee();
        Assert.assertTrue( "Could not link the Employee roots",
                           emp2.cursor( "Employee" ).linkInstances( emp1.cursor( "Employee" ) ) );
        Assert.assertEquals( "Employee should start without the test territory", 0, countTerritory( emp1 ) );

        emp1.cursor( "Territory" ).includeSubobject( source );
        emp2.cursor( "Territory" ).includeSubobject( source );

        emp1.commit();
        emp2.commit();  // Fails with a primary key violation if the duplicate isn't detected.

        emp1.drop();
        emp2.drop();
        region.drop();

        View check = activateEmployee();
        Assert.assertEquals( "Employee should have the test territory once", 1, countTerritory( check ) );
        check.drop();
    }
}
