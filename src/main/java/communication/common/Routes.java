package communication.common;

// rotte
public final class Routes {

    public static final String HEALTH = "/health";
    public static final String EMERGENCIES = "/emergencies";
    public static final String SNAPSHOT = "/snapshot";
    private static final String CONTRACT_NET = "/contract-net";
    private static final String LOAN = "/loan";
    public static final String CALL_FOR_PROPOSAL = CONTRACT_NET + "/call-for-proposal";
    public static final String RESOLUTION = CONTRACT_NET + "/resolution";
    public static final String ARRIVED_ON_SCENE = LOAN + "/arrived-on-scene";
    public static final String ON_SCENE_DEADLINE = LOAN + "/on-scene-deadline";
    public static final String INTERVENTION_COMPLETED = LOAN + "/intervention-completed";
}