package org.fuin.porelo.build.http.directory;

import java.util.List;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.build.api.TokenReach.Need;
import org.fuin.porelo.build.api.TokenReach.State;

/** A reach no read could tell. */
public final class UnknownReach {

    private UnknownReach() {}

    /**
     * Every need as unknown, for a token the forge would not even name.
     *
     * @param members The forge's name for the members permission.
     * @param administration Its name for the administration permission.
     * @param contents Its name for the contents permission.
     * @param workflows Its name for the workflows permission.
     * @return One reach per need, in order.
     */
    public static List<TokenReach> of(
            String members, String administration, String contents, String workflows) {
        return List.of(
                new TokenReach(Need.MEMBERS, members, State.UNKNOWN),
                new TokenReach(Need.ADMINISTRATION, administration, State.UNKNOWN),
                new TokenReach(Need.CONTENTS, contents, State.UNKNOWN),
                new TokenReach(Need.WORKFLOWS, workflows, State.UNKNOWN));
    }
}
