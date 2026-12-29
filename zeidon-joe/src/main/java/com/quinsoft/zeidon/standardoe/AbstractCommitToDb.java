/**
    This file is part of the Zeidon Java Object Engine (Zeidon JOE).

    Zeidon JOE is free software: you can redistribute it and/or modify
    it under the terms of the GNU Lesser General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    Zeidon JOE is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Lesser General Public License for more details.

    You should have received a copy of the GNU Lesser General Public License
    along with Zeidon JOE.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2009-2015 QuinSoft
 */
package com.quinsoft.zeidon.standardoe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import com.quinsoft.zeidon.CommitOptions;
import com.quinsoft.zeidon.Committer;
import com.quinsoft.zeidon.EntityIterator;
import com.quinsoft.zeidon.Task;
import com.quinsoft.zeidon.View;
import com.quinsoft.zeidon.dbhandler.DbHandler;
import com.quinsoft.zeidon.dbhandler.JdbcHandlerUtils;
import com.quinsoft.zeidon.objectdefinition.AttributeDef;
import com.quinsoft.zeidon.objectdefinition.EntityDef;

/**
 * Implements code common to CommitToSqlWithDbGeneratedKeys and CommitToDbUsingGenkeyHandler.
 *
 */
abstract class AbstractCommitToDb implements Committer
{
    protected List<ViewImpl>       viewList;
    protected CommitOptions        options;
    protected DbHandler            dbHandler;
    protected JdbcHandlerUtils     helper;
    protected Task                 task;

    abstract protected void commitExcludes(View view, ObjectInstance oi, EntityInstanceImpl lastEntityInstance);
    abstract protected void commitDeletes(ViewImpl view, ObjectInstance oi, EntityInstanceImpl lastEntityInstance);
    abstract protected void commitCreates(ViewImpl view, ObjectInstance oi);
    abstract protected void commitIncludes(ViewImpl view, ObjectInstance oi);
    abstract protected void commitUpdates(View view, ObjectInstance oi);

    @Override
    public void init( Task task, List<? extends View> list, CommitOptions options )
    {
        this.options = options;
        this.task = task;
        this.viewList = new ArrayList<ViewImpl>();
        for ( View v : list )
            viewList.add( ((InternalView) v).getViewImpl() );

        // Grab the first view to use as a task qualifier and for getting a dbhandler.
        // TODO: We're using the first view in the list but maybe we should do something different?
        //       We'd like to some day support commits across multiple DBs.
        ViewImpl firstView = viewList.get( 0 );
        helper = new JdbcHandlerUtils( this.options, firstView.getLodDef().getDatabase() );
        dbHandler = helper.getDbHandler();
    }

    protected void commitView(ViewImpl view)
    {
        // Set up view to allow the DBhandler to access hidden entities.
        boolean oldValue = view.setAllowHiddenEntities( true );

        ObjectInstance oi = view.getObjectInstance();

        // TODO: implement optimistic locking check.

        EntityInstanceImpl lastEntityInstance = oi.getLastEntityInstance();

        commitExcludes( view, oi, lastEntityInstance );
        commitDeletes( view, oi, lastEntityInstance );
        commitCreates( view, oi );
        commitIncludes( view, oi );
        commitUpdates( view, oi );

        view.setAllowHiddenEntities( oldValue );
    }

    /**
     * Writes an updated entity to the DB and flags it and its linked instances as updated,
     * so they aren't written again and cleanupOI resets their update flags.
     *
     * If only the FKs were updated (the EI has no update authority; see
     * CommitMultipleOIs) we don't flag the linked instances.  Linked instances share attribute
     * values, so flagging them would make cleanupOI clear update flags for changes that weren't
     * written, e.g. a linked instance in another OI that has update authority.
     */
    protected void updateEntity( View view, EntityInstanceImpl ei )
    {
        view.cursor( ei.getEntityDef() ).setCursor( ei );
        dbHandler.updateEntity( view, ei );

        if ( ei.dbhUpdateForeignKeysOnly )
            return;

        for ( EntityInstanceImpl linked : ei.getAllLinkedInstances() )
            linked.dbhUpdated = true;
    }

    /**
     * Called after a commit. Reset the entity/attribute update flags to false,
     * remove deleted entities from the OI.
     * @param oi
     */
    protected void cleanupOI(ObjectInstance oi)
    {
        // We can't use an iterator because we are potentially removing entities.
        for ( EntityInstanceImpl ei = oi.getRootEntityInstance(); ei != null; ei = ei.getNextHier() )
        {
            Collection<EntityInstanceImpl> linkedInstances = ei.getAllLinkedInstances();
            for ( EntityInstanceImpl linked : linkedInstances )
            {
                if ( linked.dbhDeleted || linked.dbhExcluded )
                {
                    // Turn off the flags so if we come to these again (via other linked
                    // instances) we don't do it again.
                    EntityIterator<EntityInstanceImpl> linkedChildren = linked.getChildrenHier( true, false );
                    for ( EntityInstanceImpl linkedChild : linkedChildren )
                        linkedChild.dbhDeleted = linkedChild.dbhExcluded = false;

                    // We're going to remove 'linked' and its children from the OI.  If
                    // 'linked' is also ei then reset ei so we don't bother trying to
                    // drop any of its children.
                    if ( linked == ei )
                        ei = ei.getLastChildHier();

                    linked.dropEntity(); // Remove the ei from the chain.
                    continue;
                }

                if ( linked.dbhCreated )
                    linked.setCreated( false );
                if ( linked.dbhIncluded )
                    linked.setIncluded( false );
                if ( linked.dbhUpdated || linked.dbhCreated )
                    linked.setUpdated( false );

                EntityDef entityDef = linked.getEntityDef();

                // For created/included entities we need to indicate that they don't have
                // any children that need to be lazy-loaded.
                if ( linked.dbhCreated || linked.dbhIncluded )
                {
                    linked.flagAllChildrenAsLazyLoaded();
                }

                // Linked instances share their persistent attribute values (and so the
                // attribute updated flags), including linked instances in other OIs.  Only
                // clear the flags if this commit wrote the row (dbhUpdated is set on every
                // linked instance after an update).  Otherwise, e.g. when the entity was only
                // included here and has no update permission, clearing them would lose
                // changes that another OI still needs to commit.  Keys are handled by the
                // include/exclude logic so we always clear those.
                boolean written = linked.dbhUpdated || linked.dbhCreated;
                for ( AttributeDef attributeDef : entityDef.getAttributes() )
                {
                    if ( ! attributeDef.isPersistent() )
                        continue;

                    if ( written || attributeDef.isKey() || attributeDef.isForeignKey() || attributeDef.isAutoSeq() )
                        linked.getInternalAttribute( attributeDef ).setUpdated( false );
                }
            }
        }

        oi.setUpdated( false );
        oi.setUpdatedFile( false );
    }

    /**
     * Called after ei's include or exclude has been written to the DB.  Flags the linked
     * instances that represent the same physical relationship (dbhIncluded/dbhExcluded) so
     * it isn't written again.  Linked instances can be in other OIs; cleanupOI() then clears
     * their include/exclude flags.
     * <p>
     * Phase I: a linked twin of ei, reached from the same end of the relationship, under a
     * parent that is linked to ei's parent.  Phase II: the inverse, a linked twin of ei's
     * parent under a linked twin of ei, reached from the other end.  The direction matters
     * for recursive relationships, where P1-&gt;P2 and P2-&gt;P1 are different rows.
     */
    protected void markDuplicateRelationships(EntityInstanceImpl ei)
    {
        EntityInstanceImpl parent = ei.getParent();
        EntityDef         entityDef = ei.getEntityDef();

        // Duplicate relationship searching phase I, see if a linked instance to
        // the target instance in the same object instance represents the
        // same relationship type AND has the same parent.
        for ( EntityInstanceImpl linked : ei.getLinkedInstances() )
        {
            // Check to make sure linked EI has a parent--it is possible for a root
            // to be flagged as included and we don't care about roots.
            if ( linked.isDeleted() || linked.getParent() == null )
                continue;

            if ( ei.isExcluded() )
            {
                if ( ! linked.isExcluded() )
                    continue;
            }
            else
            {
                if ( ! linked.isIncluded() )
                    continue;
            }

            EntityDef linkedEntityDef = linked.getEntityDef();

            // Linked EI must have the same relationship and it can't be derived.
            if ( linkedEntityDef.getErRelToken() != entityDef.getErRelToken() ||
                 linkedEntityDef.isDerivedPath() )
            {
                continue;
            }

            // ...and the same direction.  In a recursive relationship (e.g. Person ->
            // MailingPerson) the token alone doesn't say which row holds the FK.
            if ( linkedEntityDef.isErRelLink() != entityDef.isErRelLink() )
                continue;

            // Now check to see if the parents are linked.
            EntityInstanceImpl linkParent = linked.getParent();
            for ( EntityInstanceImpl parentLinked : linkParent.getLinkedInstances() )
            {
                if ( parentLinked == parent )
                {
                    if ( ei.isExcluded() )
                        linked.dbhExcluded = true;
                    else
                        linked.dbhIncluded = true;

                    break;
                }
            }
        } // for each linked instance...

        // Duplicate relationship searching, phase II, see if the parent of
        // the instance has a linked instance representing the same relationship
        // type which is also a child of one of the targets linked instances.

        // If the parent isn't linked then there are no duplicate relationships.
        if ( parent.getLinkedInstances().size() == 0 )
            return;

        for ( EntityInstanceImpl linked : parent.getLinkedInstances() )
        {
            // Check for appropriate include/exclude flag.
            if ( ei.isExcluded() )
            {
                if ( ! linked.isExcluded() )
                    continue;
            }
            else
            {
                if ( ! linked.isIncluded() )
                    continue;
            }

            EntityDef linkedEntityDef = linked.getEntityDef();

            // Check to see if the relationship for the EI linked to the parent is
            // the same as the relationship of the original EI.
            if ( linkedEntityDef.getErRelToken() != entityDef.getErRelToken() )
                continue; // Nope.

            // 'linked' is the inverse of ei (parent and child swapped), so it must be
            // reached from the other end of the relationship.  If it's the same end then
            // it's a recursive relationship going the other way: A->B and B->A are
            // different rows (each child holds its own FK), so it's not a duplicate.
            if ( linkedEntityDef.isErRelLink() == entityDef.isErRelLink() )
                continue;

            // OK, we have an EI ('linked') that has the same relationship as
            // ei.  Check to see if the parent of 'linked' (grandParent)
            // is linked with ei.  If they are linked then 'linked'
            // has the same physical relationship as ei.
            EntityInstanceImpl grandParent = linked.getParent();
            for ( EntityInstanceImpl gp : ei.getLinkedInstances() )
            {
                if ( gp == grandParent )
                {
                    if ( ei.isExcluded() )
                        linked.dbhExcluded = true;
                    else
                        linked.dbhIncluded = true;

                    break;
                }
            }
        } // for each linked instance of parent...
    } // markDuplicateRelationships()
}
