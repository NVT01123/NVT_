package dev.nvt.screenrelay;

// Unit step response of a damped spring, evaluated at elapsed time for any refresh rate.
final class SpringCurve {
    static final SpringCurve OPEN = new SpringCurve(450, 0.72);
    static final SpringCurve CLOSE = new SpringCurve(650, 0.90);
    static final SpringCurve PRESS = new SpringCurve(2600, 0.90);
    static final SpringCurve RELEASE = new SpringCurve(1450, 0.82);
    static final SpringCurve MENU_OPEN = new SpringCurve(500, 0.70);
    static final SpringCurve MENU_CLOSE = new SpringCurve(750, 0.90);
    static final SpringCurve DRAG = new SpringCurve(800, 0.78);

    private final double decay;
    private final double frequency;

    private SpringCurve(double stiffness, double damping) {
        decay = damping * Math.sqrt(stiffness);
        frequency = Math.sqrt(stiffness - decay * decay);
    }

    float at(float millis) {
        double seconds = Math.max(0, millis) / 1000.0;
        double phase = frequency * seconds;
        double residual = Math.cos(phase) + decay / frequency * Math.sin(phase);
        return (float) (1 - Math.exp(-decay * seconds) * residual);
    }
}
