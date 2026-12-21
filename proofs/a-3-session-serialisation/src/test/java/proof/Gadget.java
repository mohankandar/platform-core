package proof;

import java.io.ObjectInputStream;
import java.io.Serializable;

/** Stands for any class an attacker would like the session table to instantiate. Records whether it ever was. */
public class Gadget implements Serializable {
    public static volatile boolean instantiated;
    public String command = "x";

    public Gadget() {
        instantiated = true;
    }

    private void readObject(ObjectInputStream in) throws java.io.IOException, ClassNotFoundException {
        instantiated = true;
        in.defaultReadObject();
    }
}
