package game.net;

import engine.ecs.Component;
import engine.net.BitReader;
import engine.net.BitWriter;
import engine.net.replication.NetState;

/**
 * The shared score of the co-op example: how often the players rang the bell. Only the host changes it
 * ({@link CoopHost}); because the component implements {@link NetState}, the replication sends {@link #rings()} along
 * with the bell's position, and every client's copy shows the same number.
 */
public final class Bell extends Component implements NetState {
  /** How close (in metres, from the bell's centre to the player's) a player must be to ring it. */
  public static final float RANGE = 3.5f;

  private int rings;

  /** How often the bell has been rung (the host's count, on every machine). */
  public int rings() {
    return this.rings;
  }

  /** Rings the bell once. Call it on the host only: on a client the next snapshot overwrites it. */
  void ring() {
    this.rings++;
  }

  // the host writes its state into every snapshot that changes it; the clients read it into their copy

  @Override
  public void writeState(BitWriter out) {
    out.writeVarInt(this.rings);
  }

  @Override
  public void readState(BitReader in) {
    this.rings = in.readVarInt();
  }
}
