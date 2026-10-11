package dev.fugu.crafting;

interface RollSource {
    double nextDouble();

    int nextInt(int bound);

    static RollSource of(java.util.Random random) {
        return new RollSource() {
            @Override
            public double nextDouble() {
                return random.nextDouble();
            }

            @Override
            public int nextInt(int bound) {
                return random.nextInt(bound);
            }
        };
    }
}
