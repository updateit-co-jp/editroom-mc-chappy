package jp.updateit.editroom.mcchappy.ui;

public final class AuxiliaryTableRowsTestMain {
    private AuxiliaryTableRowsTestMain() { }

    public static void main(String[] args) {
        expect(0, 1);
        expect(1, 1);
        expect(2, 2);
        expect(4, 4);
        expect(5, 5);
        expect(6, 5);
        expect(10_000, 5);
        System.out.println("AUXILIARY TABLE ROWS TEST PASSED");
    }

    private static void expect(int items, int wanted) {
        if (AuxiliaryTableRows.visibleRows(items) != wanted) {
            throw new AssertionError("items=" + items + ", expected rows=" + wanted);
        }
    }
}
