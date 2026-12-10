// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's InstanceHandleImpl, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceHandle;

/** An instance's link to whatever holds it: an instancer while it is drawn, a placeholder otherwise. */
final class Handle<I extends Instance> implements InstanceHandle {
    State<I> state;
    int index;

    Handle(State<I> state) {
        this.state = state;
    }

    @Override
    public void setChanged() {
        state = state.setChanged(index);
    }

    @Override
    public void setDeleted() {
        state = state.setDeleted(index);
        index = -1;
    }

    @Override
    public void setVisible(boolean visible) {
        state = state.setVisible(this, index, visible);
    }

    @Override
    public boolean isVisible() {
        return state instanceof PackedInstancer<?>;
    }

    /** Each call returns the state the handle is in afterwards. */
    interface State<I extends Instance> {
        State<I> setChanged(int index);

        State<I> setDeleted(int index);

        State<I> setVisible(Handle<I> handle, int index, boolean visible);
    }

    /** A hidden instance waits outside its instancer and rejoins it when shown. */
    record Hidden<I extends Instance>(InstancerKey<I> key, Instancers owner, I instance) implements State<I> {
        @Override
        public State<I> setChanged(int index) {
            return this;
        }

        @Override
        public State<I> setDeleted(int index) {
            return this;
        }

        @Override
        public State<I> setVisible(Handle<I> handle, int index, boolean visible) {
            return visible ? owner.instancer(key).reveal(handle, instance) : this;
        }

        /** Whether showing the instance would put it in the given instancer. */
        boolean returnsTo(PackedInstancer<I> instancer) {
            return owner == instancer.owner && key.equals(instancer.key);
        }
    }

    /** A deleted instance ignores every call. */
    enum Deleted implements State<Instance> {
        INSTANCE;

        @SuppressWarnings("unchecked")
        static <I extends Instance> State<I> state() {
            return (State<I>) (State<?>) INSTANCE;
        }

        @Override
        public State<Instance> setChanged(int index) {
            return this;
        }

        @Override
        public State<Instance> setDeleted(int index) {
            return this;
        }

        @Override
        public State<Instance> setVisible(Handle<Instance> handle, int index, boolean visible) {
            return this;
        }
    }
}
