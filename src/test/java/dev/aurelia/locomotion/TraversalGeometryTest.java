package dev.aurelia.locomotion;

import dev.aurelia.locomotion.PathGrid.NodePos;
import dev.aurelia.locomotion.TraversalGeometry.Box;
import dev.aurelia.locomotion.TraversalGeometry.Point;
import dev.aurelia.locomotion.TraversalGeometry.Shapes;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TraversalGeometryTest {
    private static final Box BODY = new Box(-0.3, 0, -0.3, 0.3, 1.8, 0.3);
    private static final Box FLOOR = new Box(-10, -1, -10, 10, 0, 10);
    private static final Point START = new Point(0.5, 0, 0.5);
    private static final Point END = new Point(1.5, 0, 0.5);

    @Test
    void suspendedPipeBlocksSweepAndCannotBeAnAutomaticStep() {
        Shapes pipe = bounds -> List.of(FLOOR, new Box(1, 0.25, 0, 2, 0.50, 1));
        Shapes slab = bounds -> List.of(FLOOR, new Box(1, 0, 0, 2, 0.50, 1));

        assertEquals(END, TraversalGeometry.grounded(pipe, BODY, new NodePos(1, 0, 0)));
        assertFalse(TraversalGeometry.clear(pipe, BODY, START, END));
        Point slabFeet = TraversalGeometry.grounded(slab, BODY, new NodePos(1, 0, 0));
        assertEquals(END.atHeight(0.5), slabFeet);
        assertTrue(TraversalGeometry.step(slab, BODY, START, slabFeet));

        Shapes carpet = bounds -> List.of(FLOOR, new Box(1, 0, 0, 2, 0.0625, 1));
        assertEquals(END.atHeight(0.0625), TraversalGeometry.grounded(carpet, BODY, new NodePos(1, 0, 0)));
    }

    @Test
    void lowCeilingBlocksTheLiftButBoundaryContactAllowsPassingBelowAnOverhang() {
        Shapes lowCeiling = bounds -> List.of(FLOOR, new Box(1, 0, 0, 2, 0.5, 1),
                new Box(0, 2, 0, 2, 3, 1));
        assertFalse(TraversalGeometry.step(lowCeiling, BODY, START, END.atHeight(0.5)));
        Shapes boundary = bounds -> List.of(FLOOR, new Box(1, 1.8, 0, 2, 2.1, 1));
        assertTrue(TraversalGeometry.clear(boundary, BODY, START, END));
        assertFalse(TraversalGeometry.clear(boundary, BODY, START.atHeight(0.01), END.atHeight(0.01)));
    }

    @Test
    void diagonalCornerAndNeighborOverhangBlockSmoothedSegment() {
        Point diagonal = new Point(1.5, 0, 1.5);
        Shapes pinch = bounds -> List.of(FLOOR, new Box(1, 0, 0, 2, 2, 1));
        assertTrue(TraversalGeometry.clear(pinch, BODY, START, START));
        assertTrue(TraversalGeometry.clear(pinch, BODY, diagonal, diagonal));
        assertFalse(TraversalGeometry.clear(pinch, BODY, START, diagonal));
        Shapes overhangingNeighbor = bounds -> List.of(FLOOR, new Box(1, 0.65, 0.74, 2, 1.5, 1.5));
        assertFalse(TraversalGeometry.clear(overhangingNeighbor, BODY, START, END));
        assertFalse(TraversalGeometry.clear(bounds -> null, BODY, START, END));
    }

    @Test
    void smoothingRequiresSupportThroughoutTheSegment() {
        Point far = new Point(4.5, 0, 0.5);
        Shapes gap = bounds -> List.of(new Box(0, -1, 0, 2, 0, 1), new Box(3, -1, 0, 5, 0, 1));
        assertTrue(TraversalGeometry.clear(gap, BODY, START, far));
        assertFalse(TraversalGeometry.supportedRun(gap, BODY, START, far));
        Shapes joined = bounds -> List.of(new Box(0, -1, 0, 2, 0, 1), new Box(2, -1, 0, 5, 0, 1));
        assertTrue(TraversalGeometry.supportedRun(joined, BODY, START, far));
    }

    @Test
    void eyeInsideBlockCellMayStillMissTheCollisionShape() {
        Box protrusion = new Box(0, 0.25, 0, 1, 0.5, 1);
        assertFalse(protrusion.containsInterior(new Point(0.5, 0.8, 0.5)));
        assertFalse(protrusion.containsInterior(new Point(0.5, 0.5, 0.5)));
        assertTrue(protrusion.containsInterior(new Point(0.5, 0.4, 0.5)));
    }
}
