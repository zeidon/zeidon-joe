package com.quinsoft.zeidon.test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import com.quinsoft.zeidon.CursorResult;
import com.quinsoft.zeidon.EntityCursor;
import com.quinsoft.zeidon.EntityInstance;
import com.quinsoft.zeidon.ObjectEngine;
import com.quinsoft.zeidon.Task;
import com.quinsoft.zeidon.View;
import com.quinsoft.zeidon.standardoe.JavaObjectEngine;
import com.quinsoft.zeidon.utils.QualificationBuilder;

/**
 * Cursor navigation tests against Northwind (read only).
 */
public class TestNorthwindCursor
{
    // Order 10294 has 5 products; 3 of them (Chai, Ipoh Coffee, Rhönbräu Klosterbier)
    // are Beverages.  Keys use GeneratedKeyDomain, so the tests match on names.
    private static final int    ORDER_ID = 10294;
    private static final String CATEGORY = "Beverages";

    private ObjectEngine oe;
    private Task         northwind;
    private View         order;

    @Before
    public void setUp()
    {
        oe = JavaObjectEngine.getInstance();
        northwind = oe.createTask( "Northwind" );
        order = new QualificationBuilder( northwind ).setLodDef( "Order" )
                                                     .addAttribQual( "OrderId", ORDER_ID )
                                                     .activate();
    }

    @After
    public void tearDown()
    {
        northwind.dropTask();
    }

    /**
     * Names of the order's products in CATEGORY, in cursor order, read by walking the
     * OrderDetails (no scoping).
     */
    private List<String> productsInCategory()
    {
        List<String> products = new ArrayList<>();
        for ( EntityInstance detail : order.cursor( "OrderDetail" ).eachEntity() )
        {
            if ( CATEGORY.equals( order.cursor( "Category" ).getAttribute( "CategoryName" ).getString() ) )
                products.add( currentProduct() );
        }

        return products;
    }

    private String currentProduct()
    {
        return order.cursor( "Product" ).getAttribute( "ProductName" ).getString();
    }

    /**
     * setLast( attribute, value, scopingEntity ) finds the last matching entity anywhere under
     * the scoping entity (here Category under Product under OrderDetail under Order), and
     * setPrev with the same arguments walks back through the rest.
     */
    @Test
    public void testSetLastWithAttributeValueAndScoping()
    {
        List<String> expected = productsInCategory();
        Assert.assertTrue( "Test order should have at least 2 products in category " + CATEGORY,
                           expected.size() >= 2 );
        Assert.assertTrue( "Not every product should be in the category",
                           expected.size() < order.cursor( "OrderDetail" ).getEntityCount() );

        EntityCursor category = order.cursor( "Category" );
        order.cursor( "OrderDetail" ).setFirst();  // Start somewhere other than the answer.

        Assert.assertEquals( CursorResult.SET, category.setLast( "CategoryName", CATEGORY, "Order" ) );
        Assert.assertEquals( "setLast should find the last product in the category",
                             expected.get( expected.size() - 1 ), currentProduct() );
        Assert.assertEquals( CATEGORY, category.getAttribute( "CategoryName" ).getString() );

        // Walk back with setPrev; together with setLast that's every match, in reverse.
        List<String> found = new ArrayList<>();
        found.add( currentProduct() );
        while ( category.setPrev( "CategoryName", CATEGORY, "Order" ).isSet() )
            found.add( currentProduct() );
        Collections.reverse( found );
        Assert.assertEquals( "setLast + setPrev within Order", expected, found );

        // No match.
        String before = currentProduct();
        Assert.assertEquals( CursorResult.NULL, category.setLast( "CategoryName", "No such category", "Order" ) );
        Assert.assertEquals( "Cursor shouldn't move when nothing matches", before, currentProduct() );
    }

    /**
     * With the parent as scoping entity (or no scoping entity) setLast( attribute, value, scope )
     * only searches the twins, like setLast( attribute, value ).
     */
    @Test
    public void testSetLastWithAttributeValueScopedByParent()
    {
        EntityCursor detail = order.cursor( "OrderDetail" );
        detail.setFirst();
        String firstProduct = currentProduct();

        EntityCursor product = order.cursor( "Product" );
        Assert.assertEquals( CursorResult.SET, product.setLast( "ProductName", firstProduct, "OrderDetail" ) );
        Assert.assertEquals( firstProduct, currentProduct() );

        // The first product isn't a twin of the last OrderDetail's product, so it isn't found
        // within OrderDetail (or with no scoping)...
        detail.setLast();
        Assert.assertNotEquals( firstProduct, currentProduct() );
        Assert.assertEquals( CursorResult.NULL, product.setLast( "ProductName", firstProduct, "OrderDetail" ) );
        Assert.assertEquals( CursorResult.NULL, product.setLast( "ProductName", firstProduct, "" ) );

        // ...but it is found within Order.
        Assert.assertEquals( CursorResult.SET, product.setLast( "ProductName", firstProduct, "Order" ) );
        Assert.assertEquals( firstProduct, currentProduct() );
    }
}
