package com.quinsoft.zeidon.test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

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

    private Connection connect() throws Exception
    {
        String db = getClass().getClassLoader().getResource( "testdata/northwind/data/northwind.sqlite" ).getPath();
        return DriverManager.getConnection( "jdbc:sqlite:" + db );
    }

    /**
     * Remove the test row with JDBC so each run starts clean, even if a test failed before it
     * could exclude the territory itself.
     */
    private void removeTestRow() throws Exception
    {
        try ( Connection conn = connect();
              PreparedStatement stmt = conn.prepareStatement( "DELETE FROM employeeterritories WHERE EmployeeID = ? AND TerritoryID = ?" ) )
        {
            stmt.setInt( 1, EMPLOYEE_ID );
            stmt.setString( 2, TERRITORY_ID );
            stmt.executeUpdate();
        }
    }

    private void insertTestRow() throws Exception
    {
        try ( Connection conn = connect();
              PreparedStatement stmt = conn.prepareStatement( "INSERT INTO employeeterritories ( EmployeeID, TerritoryID ) VALUES ( ?, ? )" ) )
        {
            stmt.setInt( 1, EMPLOYEE_ID );
            stmt.setString( 2, TERRITORY_ID );
            stmt.executeUpdate();
        }
    }

    private Integer getTerritoryRegionId() throws Exception
    {
        try ( Connection conn = connect();
              PreparedStatement stmt = conn.prepareStatement( "SELECT RegionID FROM territories WHERE TerritoryID = ?" ) )
        {
            stmt.setString( 1, TERRITORY_ID );
            try ( ResultSet rs = stmt.executeQuery() )
            {
                Assert.assertTrue( "Test territory " + TERRITORY_ID + " not found", rs.next() );
                return (Integer) rs.getObject( 1 );
            }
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

    /**
     * Exclude a many-to-many child (Employee.Territory) that has its own child loaded
     * (Territory.Region, FK Territory.REGIONID).  Only the EmployeeTerritories row should be
     * deleted.  CommitToSqlWithDbGeneratedKeys used to null Territory.REGIONID too, which fails
     * because REGIONID is required (and would orphan the territory if it weren't).
     */
    @Test
    public void testExcludeManyToManyWithLoadedChild() throws Exception
    {
        Integer regionId = getTerritoryRegionId();
        insertTestRow();

        View emp = activateEmployee();
        EntityCursor territory = emp.cursor( "Territory" );
        Assert.assertTrue( "Employee should have the test territory",
                           territory.setFirst( "TerritoryId", TERRITORY_ID ).isSet() );
        Assert.assertTrue( "Territory's Region child should be loaded",
                           emp.cursor( "Region" ).checkExistenceOfEntity().isSet() );

        territory.excludeEntity();
        emp.commit();
        emp.drop();

        View check = activateEmployee();
        Assert.assertEquals( "Test territory should be excluded", 0, countTerritory( check ) );
        check.drop();
        Assert.assertEquals( "Territory.RegionID should not change", regionId, getTerritoryRegionId() );
    }
}
